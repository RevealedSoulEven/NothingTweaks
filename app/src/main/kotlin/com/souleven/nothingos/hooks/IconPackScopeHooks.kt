package com.souleven.nothingos.hooks

import android.app.AndroidAppHelper
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import com.souleven.nothingos.MainHook
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.lang.reflect.Method
import java.lang.reflect.Modifier

class IconPackScopeHooks : HookModule {
    @Volatile
    private var scope = IconPackScope()

    override fun handleLoadPackage(lpparam: LoadPackageParam, prefs: Prefs) {
        if (lpparam.processName != MainHook.PKG_LAUNCHER) return

        val loader = lpparam.classLoader
        val drawingMethods = runCatching {
            val bitmapInfo = XposedHelpers.findClass("com.android.launcher3.icons.BitmapInfo", loader)
            findPackageAwareIconMethods(bitmapInfo)
        }.getOrElse {
            XposedBridge.log("$TAG Failed to inspect BitmapInfo: ${it.message}")
            return
        }
        if (drawingMethods.isEmpty()) {
            XposedBridge.log("$TAG No package-aware BitmapInfo.newIcon overload found")
            return
        }

        val drawIcon = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val flags = param.args[1] as Int
                if (flags and FLAG_THEMED == 0) return
                val packageName = param.args.lastOrNull() as? String ?: return
                if (scope.excludes(packageName)) param.args[1] = flags and FLAG_THEMED.inv()
            }
        }
        var hooked = false
        for (method in drawingMethods) {
            runCatching { XposedBridge.hookMethod(method, drawIcon) }
                .onSuccess { hooked = true }
                .onFailure { XposedBridge.log("$TAG Failed to hook $method: ${it.message}") }
        }
        if (!hooked) return

        // Refresh is optional. Future icon draws still use the latest scope if rebinding is unavailable.
        val mainHandler = Handler(Looper.getMainLooper())
        val refresh = Runnable {
            runCatching {
                val app = AndroidAppHelper.currentApplication() ?: return@Runnable
                val stateClass = XposedHelpers.findClass("com.android.launcher3.LauncherAppState", loader)
                val state = XposedHelpers.callStaticMethod(stateClass, "getInstance", app)
                val model = XposedHelpers.callMethod(state, "getModel")
                // nos4.x exposes no-arg methods, but nos5.0 adds a non-null String reason parameter
                val rebind = model.javaClass.methods.firstOrNull {
                    it.name == "rebindCallbacks" && it.acceptsOptionalReason()
                } ?: model.javaClass.methods.firstOrNull {
                    it.name == "forceReload" && it.acceptsOptionalReason()
                } ?: error("No launcher rebind method")
                if (rebind.parameterCount == 0) rebind.invoke(model)
                else rebind.invoke(model, "icon_pack_scope")
            }.onFailure {
                XposedBridge.log("$TAG Failed to rebind launcher icons: ${it.cause?.message ?: it.message}")
            }
        }
        prefs.addListener {
            val updatedScope = IconPackScope.read(prefs::getString)
            if (updatedScope != scope) {
                scope = updatedScope
                mainHandler.removeCallbacks(refresh)
                mainHandler.post(refresh)
            }
        }
    }

    private companion object {
        const val TAG = "NothingTweaks:IconPackScope"
        const val FLAG_THEMED = 1
    }
}

internal fun findPackageAwareIconMethods(bitmapInfo: Class<*>): List<Method> {
    val candidates = bitmapInfo.declaredMethods.filter { method ->
        val parameters = method.parameterTypes
        method.name == "newIcon" && !Modifier.isStatic(method.modifiers) &&
            Drawable::class.java.isAssignableFrom(method.returnType) &&
            parameters.size in 3..4 && parameters[0] == Context::class.java &&
            parameters[1] == Int::class.javaPrimitiveType && parameters.last() == String::class.java
    }
    // Prefer the drawing overload over its convenience wrapper. The icon shape type can vary.
    return candidates.filter { it.parameterCount == 4 }.ifEmpty { candidates }
}

private fun Method.acceptsOptionalReason(): Boolean =
    parameterCount == 0 ||
        (parameterCount == 1 && parameterTypes[0] == String::class.java)
