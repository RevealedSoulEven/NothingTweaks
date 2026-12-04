package com.souleven.nothingos.hooks

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.SparseArray
import android.util.SparseIntArray
import com.souleven.nothingos.MainHook.Companion.TAG
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class VolumeStepsHooks : HookModule {

    companion object {
        const val KEY_ENABLED = "pref_volume_steps_enabled"
        const val KEY_MEDIA = "pref_volume_steps_media"
        const val KEY_RING = "pref_volume_steps_ring"
        const val KEY_ALARM = "pref_volume_steps_alarm"

        const val GLOBAL_SETTINGS_KEY = "nothingtweaks_volume_steps"

        const val MIN_STEPS = 4
        const val MAX_STEPS = 32

        const val DEFAULT_MEDIA_STEPS = 16
        const val DEFAULT_RING_STEPS = 16
        const val DEFAULT_ALARM_STEPS = 16

        const val STREAM_VOICE_CALL = 0
        const val STREAM_SYSTEM = 1
        const val STREAM_RING = 2
        const val STREAM_MUSIC = 3
        const val STREAM_ALARM = 4
        const val STREAM_NOTIFICATION = 5
        const val STREAM_SYSTEM_ENFORCED = 7
        const val STREAM_DTMF = 8

        private const val AUDIO_SERVICE_CLASS = "com.android.server.audio.AudioService"
        private const val NT_AUDIO_GLYPH_CLASS = "com.android.server.audio.NtAudioGlyphServiceImpl"
        private const val NT_FEATURES_CLASS = "com.nothing.NtFeatures"
        private const val NT_FEATURES_UTILS_CLASS = "com.nothing.NtFeaturesUtils"

        // Size of the default Glyph volume array in NtAudioGlyphServiceImpl.
        // 2a/3a use 24/20 through K0(), but they are excluded below.
        private const val GLYPH_VOLUME_LEDS = 16

        // NTF_AUDIO_STEPLESS_VOLUME: stock maps media volume from a fixed
        // 160-step range before clamping to the indicator.
        private const val GLYPH_STEPLESS_STEPS = 160

        // NtFeatures ids are compiled into framework.jar. The hook resolves
        // them by name first; these values match Nothing OS 3.x/4.x builds
        // (148 only appeared in 4.x).
        private const val NT_FEATURE_PACMAN = 63
        private const val NT_FEATURE_ASTEROIDS = 80
        private const val NT_FEATURE_STEPLESS = 148

        // `15` and `7` are the AOSP default stream maxima:
        // - media streams traditionally use 15 steps;
        // - ring/alarm/notification traditionally use 7 steps.
        private const val STOCK_MAX_15 = 15
        private const val STOCK_MAX_7 = 7
    }

    private data class GlyphPolicy(
        val stockScales: Boolean,
        val steplessMedia: Boolean,
    )

    private var audioServiceRef: WeakReference<Any>? = null
    private var stockMaxStreamVolume: IntArray? = null
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val glyphHookInstalled = AtomicBoolean(false)
    private val glyphHookDisabled = AtomicBoolean(false)
    private val glyphMissingLogged = AtomicBoolean(false)
    @Volatile
    private var glyphPolicy: GlyphPolicy? = null

    @Volatile
    private var audioServiceField: Field? = null

    private val audioServiceMissingLogged = AtomicBoolean(false)

    override fun handleLoadPackage(lpparam: LoadPackageParam, prefs: Prefs) {
        if (lpparam.packageName != "android") return

        val audioServiceClass = XposedHelpers.findClassIfExists(AUDIO_SERVICE_CLASS, lpparam.classLoader)
        if (audioServiceClass == null) {
            XposedBridge.log("$TAG [VolumeSteps] AudioService class not found")
            return
        }

        try {
            // hook createStreamStates on AudioService to capture stock defaults and apply boot config
            XposedBridge.hookAllMethods(audioServiceClass, "createStreamStates", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val audioService = param.thisObject
                    audioServiceRef = WeakReference(audioService)
                    captureStockMaxVolume(audioServiceClass)
                    applyBootConfig(audioService, audioServiceClass)
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    audioServiceRef = WeakReference(param.thisObject)
                    installGlyphVolumeFix(audioServiceClass)
                }
            })

            // also capture reference on constructor
            XposedBridge.hookAllConstructors(audioServiceClass, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    audioServiceRef = WeakReference(param.thisObject)
                    captureStockMaxVolume(audioServiceClass)
                    installGlyphVolumeFix(audioServiceClass)
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("$TAG [VolumeSteps] failed to hook AudioService: ${t.message}")
        }

        installGlyphVolumeFix(audioServiceClass)

        // real-time listener: triggers whenever preferences change in NothingTweaks app
        prefs.addListener {
            mainHandler.post {
                onPrefsUpdated(prefs)
            }
        }
    }

    private fun logOnce(flag: AtomicBoolean, message: () -> String) {
        if (flag.compareAndSet(false, true)) {
            XposedBridge.log(message())
        }
    }

    private fun captureStockMaxVolume(audioServiceClass: Class<*>) {
        if (stockMaxStreamVolume != null) return
        try {
            val arr = XposedHelpers.getStaticObjectField(audioServiceClass, "MAX_STREAM_VOLUME") as? IntArray
            if (arr != null && arr.size > STREAM_DTMF) {
                stockMaxStreamVolume = arr.clone()
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG [VolumeSteps] error capturing stock volumes: ${t.message}")
        }
    }

    private fun isSteplessMediaSupported(audioServiceClass: Class<*>): Boolean {
        val stockMedia = stockMaxStreamVolume?.getOrNull(STREAM_MUSIC) ?: 0
        if (stockMedia >= 100) return true
        val classLoader = audioServiceClass.classLoader ?: return false
        return ntSupports(classLoader, ntFeature(classLoader, "NTF_AUDIO_STEPLESS_VOLUME", NT_FEATURE_STEPLESS))
    }

    private fun installGlyphVolumeFix(audioServiceClass: Class<*>) {
        if (glyphHookInstalled.get() || glyphHookDisabled.get()) return

        val classLoader = audioServiceClass.classLoader ?: ClassLoader.getSystemClassLoader()
        val glyphClass = try {
            XposedHelpers.findClassIfExists(NT_AUDIO_GLYPH_CLASS, classLoader)
        } catch (t: Throwable) {
            logOnce(glyphMissingLogged) { "$TAG [VolumeSteps] glyph volume fix: class lookup failed: ${t.message}" }
            return
        }
        if (glyphClass == null) {
            logOnce(glyphMissingLogged) { "$TAG [VolumeSteps] glyph volume fix: $NT_AUDIO_GLYPH_CLASS not found" }
            return
        }

        if (glyphClass.declaredMethods.none { it.name == "volumeChanged" }) {
            logOnce(glyphHookDisabled) { "$TAG [VolumeSteps] glyph volume fix skipped: volumeChanged not found" }
            return
        }

        try {
            XposedBridge.hookAllMethods(glyphClass, "volumeChanged", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        if (param.args.size < 2) return

                        val stream = param.args[0] as? Int ?: return
                        if (stream != STREAM_RING && stream != STREAM_MUSIC && stream != STREAM_ALARM) return
                        val index = param.args[1] as? Int ?: return
                        val instance = param.thisObject ?: return
                        val policy = resolveGlyphPolicy(instance.javaClass.classLoader ?: return)
                        // 2a/3a map the index themselves through K0(max, index, w).
                        if (policy.stockScales) return

                        val max = streamMaxVolume(instance, stream) ?: return
                        if (max <= 0) return

                        val target: Int
                        if (policy.steplessMedia && stream == STREAM_MUSIC) {
                            // Stock expects the 160-step media range even when
                            // custom steps changed the real maximum.
                            if (max == GLYPH_STEPLESS_STEPS) return
                            target = GLYPH_STEPLESS_STEPS
                        } else {
                            // 15/7 are the AOSP maxima with their own mapping;
                            // 16 is already 1:1.
                            if (max == STOCK_MAX_15 || max == STOCK_MAX_7 || max == GLYPH_VOLUME_LEDS) return
                            target = GLYPH_VOLUME_LEDS
                        }

                        val scaled = ((index.toDouble() * target) / max).roundToInt().coerceIn(0, target)
                        if (scaled == index) return

                        param.args[1] = scaled
                    } catch (_: Throwable) {
                        // Never let the compatibility hook break volume handling.
                    }
                }
            })

            logOnce(glyphHookInstalled) {
                "$TAG [VolumeSteps] glyph volume hook installed (model=${Build.MODEL}, device=${Build.DEVICE})"
            }
        } catch (t: Throwable) {
            logOnce(glyphHookDisabled) { "$TAG [VolumeSteps] glyph volume fix failed: ${t.message}" }
        }
    }

    private fun resolveGlyphPolicy(classLoader: ClassLoader): GlyphPolicy {
        glyphPolicy?.let { return it }
        val hasPacmanFeature = ntSupports(classLoader, ntFeature(classLoader, "NTF_PACMAN", NT_FEATURE_PACMAN))
        val hasAsteroidsFeature = ntSupports(classLoader, ntFeature(classLoader, "NTF_ASTEROIDS", NT_FEATURE_ASTEROIDS))
        val hasAudioSteplessVolume = ntSupports(classLoader, ntFeature(classLoader, "NTF_AUDIO_STEPLESS_VOLUME", NT_FEATURE_STEPLESS))
        val policy = GlyphPolicy(hasPacmanFeature || hasAsteroidsFeature, hasAudioSteplessVolume)
        glyphPolicy = policy
        XposedBridge.log(
            "$TAG [VolumeSteps] glyph features: pacman=$hasPacmanFeature asteroids=$hasAsteroidsFeature stepless=$hasAudioSteplessVolume"
        )
        return policy
    }

    private fun ntFeature(classLoader: ClassLoader, name: String, fallback: Int): Int =
        try {
            val cls = XposedHelpers.findClassIfExists(NT_FEATURES_CLASS, classLoader)
            if (cls == null) fallback else XposedHelpers.getStaticIntField(cls, name)
        } catch (_: Throwable) {
            fallback
        }

    private fun ntSupports(classLoader: ClassLoader, feature: Int): Boolean =
        try {
            val cls = XposedHelpers.findClassIfExists(NT_FEATURES_UTILS_CLASS, classLoader) ?: return false
            XposedHelpers.callStaticMethod(cls, "isSupport", intArrayOf(feature)) as? Boolean ?: false
        } catch (_: Throwable) {
            false
        }

    // Field names differ between builds (`pbm`, `tay`, `kia`), so find the
    // AudioService instance by type instead. Returns null if the field is
    // missing; the caller then leaves stock volume handling untouched.
    private fun findAudioService(glyph: Any): Any? {
        audioServiceField?.let { cached ->
            try {
                return cached.get(glyph)
            } catch (_: Throwable) {
                audioServiceField = null
            }
        }

        var type: Class<*>? = glyph.javaClass
        while (type != null) {
            for (field in type.declaredFields) {
                if (field.type.name == AUDIO_SERVICE_CLASS) {
                    try {
                        field.isAccessible = true
                        field.get(glyph)?.let {
                            audioServiceField = field
                            return it
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
            type = type.superclass
        }
        return null
    }

    private fun streamMaxVolume(glyph: Any, stream: Int): Int? {
        val audioService = findAudioService(glyph)
        if (audioService == null) {
            logOnce(audioServiceMissingLogged) {
                "$TAG [VolumeSteps] glyph: AudioService field not found in ${glyph.javaClass.name}"
            }
            return null
        }
        try {
            val streamStates = XposedHelpers.getObjectField(audioService, "mStreamStates") as? SparseArray<*>
            val vss = streamStates?.get(stream)
            if (vss != null) {
                val indexMax = XposedHelpers.callMethod(vss, "getMaxIndex") as? Int
                if (indexMax != null && indexMax > 0) return (indexMax + 5) / 10
            }
        } catch (_: Throwable) {
        }
        try {
            (XposedHelpers.callMethod(audioService, "getStreamMaxVolume", stream) as? Int)?.let { return it }
        } catch (_: Throwable) {
        }
        return try {
            (XposedHelpers.getStaticObjectField(audioService.javaClass, "MAX_STREAM_VOLUME") as? IntArray)
                ?.getOrNull(stream)
        } catch (_: Throwable) {
            null
        }
    }

    private fun applyBootConfig(audioService: Any, audioServiceClass: Class<*>) {
        try {
            val resolver = XposedHelpers.getObjectField(audioService, "mContentResolver") as? ContentResolver ?: return
            val raw = Settings.Global.getString(resolver, GLOBAL_SETTINGS_KEY)
            if (raw.isNullOrBlank()) return

            val map = decodeConfig(raw)
            val enabled = map["enabled"]?.toBooleanStrictOrNull() ?: false
            if (!enabled) return

            val media = map["media"]?.toIntOrNull()?.coerceIn(MIN_STEPS, MAX_STEPS)
            val ring = map["ring"]?.toIntOrNull()?.coerceIn(MIN_STEPS, MAX_STEPS)
            val alarm = map["alarm"]?.toIntOrNull()?.coerceIn(MIN_STEPS, MAX_STEPS)

            val arr = XposedHelpers.getStaticObjectField(audioServiceClass, "MAX_STREAM_VOLUME") as? IntArray ?: return
            val mediaFactor = if (isSteplessMediaSupported(audioServiceClass)) 10 else 1
            if (media != null) arr[STREAM_MUSIC] = media * mediaFactor
            if (ring != null) {
                arr[STREAM_RING] = ring
                arr[STREAM_SYSTEM] = ring
                arr[STREAM_NOTIFICATION] = ring
                arr[STREAM_SYSTEM_ENFORCED] = ring
                arr[STREAM_DTMF] = ring
            }
            if (alarm != null) arr[STREAM_ALARM] = alarm
        } catch (t: Throwable) {
            XposedBridge.log("$TAG [VolumeSteps] boot config failed: ${t.message}")
        }
    }

    private fun onPrefsUpdated(prefs: Prefs) {
        val audioService = audioServiceRef?.get() ?: return
        try {
            val enabled = prefs.getBoolean(KEY_ENABLED, false)
            val media = prefs.getInt(KEY_MEDIA, DEFAULT_MEDIA_STEPS).coerceIn(MIN_STEPS, MAX_STEPS)
            val ring = prefs.getInt(KEY_RING, DEFAULT_RING_STEPS).coerceIn(MIN_STEPS, MAX_STEPS)
            val alarm = prefs.getInt(KEY_ALARM, DEFAULT_ALARM_STEPS).coerceIn(MIN_STEPS, MAX_STEPS)

            // 1. persist to Settings.Global for the next boot
            val resolver = XposedHelpers.getObjectField(audioService, "mContentResolver") as? ContentResolver
            if (resolver != null) {
                val encoded = encodeConfig(enabled, media, ring, alarm)
                if (Settings.Global.getString(resolver, GLOBAL_SETTINGS_KEY) != encoded) {
                    Settings.Global.putString(resolver, GLOBAL_SETTINGS_KEY, encoded)
                }
            }

            // 2. apply in real-time
            applyRealtime(audioService, enabled, media, ring, alarm)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG [VolumeSteps] error updating prefs: ${t.message}")
        }
    }

    private fun applyRealtime(audioService: Any, enabled: Boolean, media: Int, ring: Int, alarm: Int) {
        val audioServiceClass = audioService.javaClass
        if (stockMaxStreamVolume == null) {
            captureStockMaxVolume(audioServiceClass)
        }
        val stock = stockMaxStreamVolume
        val streamStates = XposedHelpers.getObjectField(audioService, "mStreamStates") as? SparseArray<*> ?: return
        val maxStreamVolume = XposedHelpers.getStaticObjectField(audioServiceClass, "MAX_STREAM_VOLUME") as? IntArray ?: return

        if (!enabled) {
            // revert back to stock defaults
            if (stock != null) {
                restoreStreamToStock(streamStates, maxStreamVolume, STREAM_MUSIC, stock[STREAM_MUSIC])
                restoreStreamToStock(streamStates, maxStreamVolume, STREAM_RING, stock[STREAM_RING])
                restoreStreamToStock(streamStates, maxStreamVolume, STREAM_SYSTEM, stock[STREAM_SYSTEM])
                restoreStreamToStock(streamStates, maxStreamVolume, STREAM_NOTIFICATION, stock[STREAM_NOTIFICATION])
                restoreStreamToStock(streamStates, maxStreamVolume, STREAM_SYSTEM_ENFORCED, stock[STREAM_SYSTEM_ENFORCED])
                restoreStreamToStock(streamStates, maxStreamVolume, STREAM_DTMF, stock[STREAM_DTMF])
                restoreStreamToStock(streamStates, maxStreamVolume, STREAM_ALARM, stock[STREAM_ALARM])
                broadcastVolumeChanged(audioService, STREAM_MUSIC)
                refreshGlyph(audioService, STREAM_MUSIC)
                refreshGlyph(audioService, STREAM_RING)
                refreshGlyph(audioService, STREAM_ALARM)
            }
            return
        }

        // apply custom steps in real-time
        val mediaFactor = if (isSteplessMediaSupported(audioServiceClass)) 10 else 1
        updateStreamSteps(streamStates, maxStreamVolume, STREAM_MUSIC, media * mediaFactor)
        updateStreamSteps(streamStates, maxStreamVolume, STREAM_RING, ring)
        updateStreamSteps(streamStates, maxStreamVolume, STREAM_SYSTEM, ring)
        updateStreamSteps(streamStates, maxStreamVolume, STREAM_NOTIFICATION, ring)
        updateStreamSteps(streamStates, maxStreamVolume, STREAM_SYSTEM_ENFORCED, ring)
        updateStreamSteps(streamStates, maxStreamVolume, STREAM_DTMF, ring)
        updateStreamSteps(streamStates, maxStreamVolume, STREAM_ALARM, alarm)

        broadcastVolumeChanged(audioService, STREAM_MUSIC)
        refreshGlyph(audioService, STREAM_MUSIC)
        refreshGlyph(audioService, STREAM_RING)
        refreshGlyph(audioService, STREAM_ALARM)
    }

    private fun updateStreamSteps(
        streamStates: SparseArray<*>,
        maxStreamVolume: IntArray,
        streamType: Int,
        newSteps: Int
    ) {
        try {
            if (streamType in maxStreamVolume.indices) {
                maxStreamVolume[streamType] = newSteps
            }
            val vss = streamStates.get(streamType) ?: return
            val oldIndexMax = XposedHelpers.getIntField(vss, "mIndexMax")
            val newIndexMax = newSteps * 10

            if (oldIndexMax == newIndexMax) return

            // rescale current indices in mIndexMap proportionally so loudness ratio is preserved
            val indexMap = XposedHelpers.getObjectField(vss, "mIndexMap") as? SparseIntArray
            val indexMin = try { XposedHelpers.getIntField(vss, "mIndexMin") } catch (_: Throwable) { 0 }
            if (indexMap != null && oldIndexMax > 0) {
                for (i in 0 until indexMap.size()) {
                    val oldVal = indexMap.valueAt(i)
                    val scaledVal = ((oldVal.toDouble() * newIndexMax) / oldIndexMax).roundToInt().coerceIn(indexMin, newIndexMax)
                    indexMap.setValueAt(i, scaledVal)
                }
            }

            XposedHelpers.setIntField(vss, "mIndexMax", newIndexMax)
            XposedHelpers.callMethod(vss, "updateIndexFactors")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG [VolumeSteps] failed to update stream $streamType: ${t.message}")
        }
    }

    private fun restoreStreamToStock(
        streamStates: SparseArray<*>,
        maxStreamVolume: IntArray,
        streamType: Int,
        stockSteps: Int
    ) {
        updateStreamSteps(streamStates, maxStreamVolume, streamType, stockSteps)
    }

    private fun refreshGlyph(audioService: Any, streamType: Int) {
        try {
            XposedHelpers.getObjectField(audioService, "mNtAudioGlyphService") ?: return
            val streamStates = XposedHelpers.getObjectField(audioService, "mStreamStates") as? SparseArray<*> ?: return
            val vss = streamStates.get(streamType) ?: return
            val device = XposedHelpers.callMethod(audioService, "getDeviceForStream", streamType) as? Int ?: 0
            val index = XposedHelpers.callMethod(vss, "getIndex", device) as? Int ?: return
            val method = XposedHelpers.findMethodExact(
                audioService.javaClass,
                "sendVolumeUpdate",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            method.isAccessible = true
            method.invoke(audioService, streamType, index, index, 0, device)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG [VolumeSteps] failed to refresh Glyph for stream $streamType: ${t.message}")
        }
    }

    private fun broadcastVolumeChanged(audioService: Any, streamType: Int) {
        try {
            val ctx = XposedHelpers.getObjectField(audioService, "mContext") as? Context ?: return
            val intent = Intent("android.media.VOLUME_CHANGED_ACTION").apply {
                putExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", streamType)
            }
            ctx.sendBroadcast(intent)
        } catch (_: Throwable) {}
    }

    private fun encodeConfig(enabled: Boolean, media: Int, ring: Int, alarm: Int): String {
        return "enabled=$enabled;media=$media;ring=$ring;alarm=$alarm"
    }

    private fun decodeConfig(raw: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (part in raw.split(';')) {
            val idx = part.indexOf('=')
            if (idx > 0) {
                map[part.substring(0, idx).trim()] = part.substring(idx + 1).trim()
            }
        }
        return map
    }
}
