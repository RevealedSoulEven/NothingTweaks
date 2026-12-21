package com.souleven.nothingos.hooks

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.View
import com.souleven.nothingos.MainHook.Companion.TAG
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

class BiometricPromptHooks : HookModule {

    companion object {
        const val PREF_KEY = "pref_keep_biometric_prompt"
        private const val CLASS_AUTH_CONTAINER = "com.android.systemui.biometrics.AuthContainerView"
        private const val CLASS_AUTH_CONTROLLER = "com.android.systemui.biometrics.AuthController"
        private const val CLASS_UDFPS_CONTROLLER = "com.android.systemui.biometrics.UdfpsController"
        private const val CLASS_LAUNCHER_PROXY = "com.android.systemui.recents.LauncherProxyService"

        // BiometricRequestConstants.REASON_AUTH_BP
        private const val REASON_AUTH_BP = 3

        // Sent as soon as the home gesture starts, even if the user then returns to the app
        private const val REASON_RECENT_APPS = "recentapps"
        private const val REASON_OVERVIEW_SHOWN = "overviewShown"
    }

    // Set by the ignored "recentapps" dismissal, used to close the prompt once Recents is shown
    private var authController: Any? = null

    override fun handleLoadPackage(lpparam: LoadPackageParam, prefs: Prefs) {
        hookOutsideTap(lpparam, prefs)

        // Without the Recents callback the prompt would stay on top of Recents, so keep stock gestures
        val launcherProxyClass = XposedHelpers.findClassIfExists(CLASS_LAUNCHER_PROXY, lpparam.classLoader)
        if (launcherProxyClass == null) {
            XposedBridge.log("$TAG   [BiometricPrompt] LauncherProxyService not found")
            return
        }
        hookOverviewShown(launcherProxyClass, prefs)
        hookGestureDismiss(lpparam, prefs)
        hookFingerprintCancel(lpparam, prefs)
    }

    private fun hookOutsideTap(lpparam: LoadPackageParam, prefs: Prefs) {
        val containerClass = XposedHelpers.findClassIfExists(CLASS_AUTH_CONTAINER, lpparam.classLoader)
        if (containerClass == null) {
            XposedBridge.log("$TAG   [BiometricPrompt] AuthContainerView not found")
            return
        }

        XposedHelpers.findAndHookMethod(containerClass, "onAttachedToWindow", object : XC_MethodHook() {
            @SuppressLint("ClickableViewAccessibility")
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!prefs.getBoolean(PREF_KEY, false)) return

                // Consuming the touch keeps the scrim's click listener from cancelling
                val scrim = XposedHelpers.getObjectField(param.thisObject, "mBackgroundView") as View
                scrim.setOnTouchListener { _, _ -> true }
            }
        })
    }

    private fun hookGestureDismiss(lpparam: LoadPackageParam, prefs: Prefs) {
        val controllerClass = XposedHelpers.findClassIfExists(CLASS_AUTH_CONTROLLER, lpparam.classLoader)
        if (controllerClass == null) {
            XposedBridge.log("$TAG   [BiometricPrompt] AuthController not found")
            return
        }

        // Leaving the app closes the prompt anyway, Recents is handled by hookOverviewShown
        XposedHelpers.findAndHookMethod(controllerClass, "closeDialog", String::class.java, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.args[0] != REASON_RECENT_APPS) return
                if (!prefs.getBoolean(PREF_KEY, false)) return
                authController = param.thisObject
                param.result = null
            }
        })
    }

    private fun hookOverviewShown(launcherProxyClass: Class<*>, prefs: Prefs) {
        // The binder stub is an anonymous class, so resolve it from the field instead of its name
        XposedBridge.hookAllConstructors(launcherProxyClass, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val proxy = XposedHelpers.getObjectField(param.thisObject, "mSysUiProxy")

                XposedBridge.hookAllMethods(proxy.javaClass, "onOverviewShown", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!prefs.getBoolean(PREF_KEY, false)) return
                        val controller = authController ?: return

                        // Called on a binder thread, closeDialog must run on the main thread
                        Handler(Looper.getMainLooper()).post {
                            XposedHelpers.callMethod(controller, "closeDialog", REASON_OVERVIEW_SHOWN)
                        }
                    }
                })
            }
        })
    }

    // UdfpsController handles the same broadcast on its own and cancels the fingerprint session
    private fun hookFingerprintCancel(lpparam: LoadPackageParam, prefs: Prefs) {
        val udfpsClass = XposedHelpers.findClassIfExists(CLASS_UDFPS_CONTROLLER, lpparam.classLoader)
        if (udfpsClass == null) {
            XposedBridge.log("$TAG   [BiometricPrompt] UdfpsController not found")
            return
        }

        // The receiver is an anonymous class, so resolve it from the field instead of its name
        XposedBridge.hookAllConstructors(udfpsClass, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val controller = param.thisObject
                val receiver = XposedHelpers.getObjectField(controller, "mBroadcastReceiver") as BroadcastReceiver

                XposedHelpers.findAndHookMethod(
                    receiver.javaClass, "onReceive", Context::class.java, Intent::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val intent = param.args[1] as Intent
                            if (intent.getStringExtra("reason") != REASON_RECENT_APPS) return
                            if (!prefs.getBoolean(PREF_KEY, false)) return

                            val overlay = XposedHelpers.getObjectField(controller, "mOverlay") ?: return
                            if (XposedHelpers.callMethod(overlay, "getRequestReason") != REASON_AUTH_BP) return
                            param.result = null
                        }
                    })
            }
        })
    }
}
