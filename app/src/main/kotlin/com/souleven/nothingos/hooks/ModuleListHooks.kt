package com.souleven.nothingos.hooks

import android.app.Activity
import android.app.AndroidAppHelper
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.Window
import android.view.WindowInsets
import com.souleven.nothingos.R
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.zip.ZipFile
import kotlin.concurrent.thread

/**
 * "Modules" row on the Settings homepage that opens the SPA app list filtered to Xposed modules.
 * The SPA classes are obfuscated; names and signatures were taken from Nothing OS 4.1.
 * If any of them does not match, the feature stays off.
 */
class ModuleListHooks : HookModule {
    companion object {
        /** null when the APK could not be read, which is not a verdict. */
        fun looksLikeModule(pm: PackageManager, pkg: String): Boolean? = runCatching {
            val app = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
            META.any { app.metaData?.containsKey(it) == true } ||
                (listOf(app.sourceDir) + app.splitSourceDirs.orEmpty())
                    .filter { it.startsWith("/data/") } // ROM apps are never modules
                    .any { apk -> ZipFile(apk).use { zip -> MARKERS.any { zip.getEntry(it) != null } } }
        }.getOrNull()

        @Volatile var supported = false // true once every obfuscated class matched
        const val ROW_KEY = "top_level_nt_module_list"
        private const val OPTION = 1000
        private const val SPA = "com.android.settings.spa.SpaActivity"
        private const val APP = "com.android.settingslib.spaprivileged."
        private const val UI = "com.android.settingslib.spa.widget.ui."
        private const val FLOW = "kotlinx.coroutines.flow.Flow"
        private const val COMPOSER = "androidx.compose.runtime.o"
        private const val FN = "kotlin.jvm.functions.Function"
        private val META = listOf("xposedmodule", "xposedminversion", "xposeddescription", "xposedscope",
            "libxposed", "libxposed_minversion", "libxposed_api", "libxposed_scope")
        private val MARKERS = listOf("assets/xposed_init", "META-INF/xposed/module.prop",
            "META-INF/xposed/java_init.list")
    }

    private val ui = SettingsHooks()
    @Volatile private var pending = false
    @Volatile private var ours = false
    @Volatile private var selected = -1
    @Volatile private var enabled = false
    @Volatile private var managerOn = false
    @Volatile private var uiMenu = false // separate switch for the toggle in the normal app list
    private var scanned = false
    private var reported = false
    @Volatile private var longPress = false
    @Volatile private var filterOn = false
    @Volatile private var onList = false // a module row was drawn, and we have not left for App info
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var down: MotionEvent? = null
    private var swallow = false
    private var firedAt = 0L
    private var hold: Runnable? = null
    private lateinit var prefs: Prefs

    private val flagKeys = listOf("list", "manager", "ui_menu", "filter", "long_press").map { "pref_module_$it" }

    private fun apply(flags: List<Boolean>) {
        enabled = flags[0]
        managerOn = flags[1]
        uiMenu = flags[2]
        filterOn = flags[3]
        longPress = flags[4]
    }

    /**
     * The real values come from the app's provider, so they are read off the main thread. Until they
     * arrive, the copy saved in Settings is used; [onChanged] runs if they turn out to differ.
     */
    private fun refresh(context: Context, onChanged: () -> Unit = {}) {
        val app = context.applicationContext
        val cache = local(app)
        val known = flagKeys.map { cache.getBoolean(it, false) }
        apply(known)
        thread {
            runCatching {
                val fresh = flagKeys.map { ui.readIntegrationPref(app, prefs, it, false) }
                if (fresh != known) {
                    val edit = cache.edit()
                    flagKeys.zip(fresh).forEach { (key, value) -> edit.putBoolean(key, value) }
                    edit.apply()
                    handler.post {
                        apply(fresh)
                        onChanged()
                    }
                }
            }.onFailure { XposedBridge.log(it) }
        }
    }

    private fun local(context: Context) = context.getSharedPreferences("nt_module_list_ui", Context.MODE_PRIVATE)

    override fun handleLoadPackage(lpparam: LoadPackageParam, prefs: Prefs) {
        if (lpparam.packageName != "com.android.settings") return
        this.prefs = prefs // read later: remote prefs are not loaded this early
        try {
            install(lpparam.classLoader)
        } catch (t: Throwable) {
            XposedBridge.log("NothingTweaks: [ModuleList] disabled: $t")
        }
    }

    private fun method(cl: ClassLoader, owner: String, name: String, vararg params: String): Method =
        cl.loadClass(owner).declaredMethods.single { m ->
            m.name == name && m.parameterTypes.map { it.name } == params.toList()
        }

    private fun hook(m: Method, before: (XC_MethodHook.MethodHookParam) -> Unit = {},
                     after: (XC_MethodHook.MethodHookParam) -> Unit = {}) {
        XposedBridge.hookMethod(m, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) = before(param)
            override fun afterHookedMethod(param: MethodHookParam) = after(param)
        })
    }

    private fun install(cl: ClassLoader) {
        // resolve everything first, so a mismatch leaves Settings completely untouched
        val options = method(cl, "com.android.settings.spa.app.m", "n", "java.util.List")
        val filter = method(cl, "com.android.settings.spa.app.m", "k", FLOW, "int", FLOW)
        val item = method(cl, "com.android.settings.spa.app.m", "e", APP + "template.app.x", COMPOSER, "int")
        val tap = method(cl, "com.android.settings.spa.app.appinfo.F0", "k",
            "android.content.pm.ApplicationInfo", COMPOSER, "int")
        val page = method(cl, APP + "template.app.i0", "e", "java.lang.String", APP + "model.app.g",
            "boolean", "boolean", "boolean", "java.lang.String", FN + 3, FN + 2, FN + 3, COMPOSER, "int", "int")
        val spinner = method(cl, UI + "E0", "o", "java.util.List", "java.lang.Integer", FN + 1, COMPOSER, "int")
        val option = cl.loadClass(UI + "F0").getConstructor(Int::class.javaPrimitiveType, String::class.java)
        val spa = cl.loadClass(SPA)
        val open = method(cl, SPA, "I0", "android.content.Context", "java.lang.String")
        val menuItem = method(cl, "com.android.settingslib.spa.widget.scaffold.S0", "c",
            "java.lang.String", "boolean", FN + 0, COMPOSER, "int", "int")
        val resetItem = method(cl, "com.android.settings.spa.app.b", "a",
            "com.android.settingslib.spa.widget.scaffold.S0", COMPOSER, "int")
        val sort = method(cl, APP + "model.app.AppListViewModelImpl\$appListDataFlow\$1",
            "invokeSuspend", "java.lang.Object")
        val sorted = cl.loadClass(APP + "model.app.b").getConstructor(List::class.java, Int::class.javaPrimitiveType)
        val home = cl.loadClass("com.android.settings.homepage.TopLevelSettings")

        supported = true
        val rowHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                runCatching { addRow(param.thisObject, cl) }.onFailure { XposedBridge.log(it) }
            }
        }
        XposedBridge.hookAllMethods(home, "onCreatePreferences", rowHook)
        XposedBridge.hookAllMethods(home, "onResume", rowHook)
        XposedBridge.hookAllMethods(home, "onPreferenceTreeClick", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (ui.getPrefKey(param.args[0]) != ROW_KEY) return
                pending = true
                open.isAccessible = true
                open.invoke(null, XposedHelpers.callMethod(param.thisObject, "getContext"), "AllAppList")
                param.result = true
            }
        })

        val track = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as Activity
                refresh(activity)
                val intent = activity.intent
                currentSpa = activity
                if (pending) intent.putExtra(ROW_KEY, true)
                pending = false
                ours = intent.getBooleanExtra(ROW_KEY, false)
            }
        }
        XposedBridge.hookAllMethods(spa, "onCreate", track)
        XposedBridge.hookAllMethods(spa, "onResume", track)

        // three-dot menu of our page: drop the stock items and add our own
        val menuText = ThreadLocal<String>()
        hook(menuItem, before = { p -> if (ours && p.args[0] != menuText.get()) p.result = null })
        hook(resetItem, before = hook@{ p ->
            if (!ours) return@hook
            val activity = currentSpa ?: return@hook
            val showAll = local(activity).getBoolean("show_all", false)
            val label = string(if (showAll) R.string.module_list_hide_no_ui else R.string.module_list_show_no_ui)
            val type = menuItem.parameterTypes[2]
            val click = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { me, m, args ->
                if (m.declaringClass == Any::class.java) return@newProxyInstance identity(me, m, args)
                runCatching {
                    local(activity).edit().putBoolean("show_all", !showAll).apply()
                    activity.recreate()
                }
                null
            }
            menuText.set(label)
            menuItem.isAccessible = true
            menuItem.invoke(p.args[0], label, true, click, p.args[1], 0, 0)
            if (managerOn && !hasManagerButton) { // fallback: the top bar button could not be installed
                val open = string(R.string.module_open_manager)
                val openClick = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { me, m, args ->
                    if (m.declaringClass == Any::class.java) return@newProxyInstance identity(me, m, args)
                    openManager(activity, "")
                    null
                }
                menuText.set(open)
                menuItem.invoke(p.args[0], open, true, openClick, p.args[1], 0, 0)
            }
            menuText.remove()
            p.result = null
        })
        // Compose rows only know taps, so the list window is watched: after a 300 ms still hold
        // the touch is released for the finger, and the row fires while it is still down.
        XposedBridge.hookAllMethods(spa, "onCreate", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (longPress) watchHolds(param.thisObject as Activity)
            }
        })

        // the list arrives alphabetically; apply the user's order to the modules filter
        hook(sort, after = order@{ p ->
            val data = p.result ?: return@order
            if (selected != OPTION || data.javaClass != sorted.declaringClass) return@order
            val order = savedOrder()
            if (order.isEmpty()) return@order
            val list = data.javaClass.declaredFields.first { List::class.java.isAssignableFrom(it.type) }
                .apply { isAccessible = true }.get(data) as List<*>
            p.result = sorted.newInstance(list.sortedBy { entry ->
                order.indexOf(packageOf(entry!!)).let { if (it < 0) Int.MAX_VALUE else it }
            }, OPTION)
        })

        runCatching { addManagerButton(cl) }
            .onFailure { XposedBridge.log("NothingTweaks: [ModuleList] no manager button: $it") }

        // normal app list: put a "hide apps without UI" toggle between "show system" and "reset"
        hook(resetItem, before = toggle@{ p ->
            // odd "changed" = that item recomposing alone; our toggle is not part of its scope
            if (ours || !uiMenu || (p.args[2] as Int) and 1 != 0) return@toggle
            val activity = currentSpa ?: return@toggle
            val showAll = local(activity).getBoolean("show_all_list", true)
            val label = string(if (showAll) R.string.apps_hide_no_ui else R.string.apps_show_no_ui)
            val type = menuItem.parameterTypes[2]
            val click = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { me, m, args ->
                if (m.declaringClass == Any::class.java) return@newProxyInstance identity(me, m, args)
                runCatching {
                    local(activity).edit().putBoolean("show_all_list", !showAll).apply()
                    activity.recreate()
                }
                null
            }
            menuItem.isAccessible = true
            menuItem.invoke(p.args[0], label, true, click, p.args[1], 0, 0)
        })

        hook(page, before = { p -> if (ours) p.args[0] = string(R.string.module_list_title) })
        hook(spinner, before = { p -> if (ours) p.args[0] = emptyList<Any>() })
        hook(options, after = hook@{ p ->
            val list = (p.result as List<*>).toMutableList()
            if (!ours && !filterOn) return@hook
            list.add(if (ours) 0 else list.size, option.newInstance(OPTION, string(R.string.module_list_title)))
            p.result = list
        })
        hook(filter, before = { p ->
            selected = p.args[1] as Int
            if (selected == OPTION) {
                p.result = modulesOnly(p.args[2]!!, filter.returnType)
            } else if (!ours && hideInList()) {
                // other filters keep their own logic, on an input without screenless apps
                p.args[2] = filtered(p.args[2]!!, filter.parameterTypes[2]) { context, info ->
                    target(context.packageManager, info.packageName) != null
                }
            }
        })
        val inRow = ThreadLocal<Boolean>()
        hook(item, before = { inRow.set(true); if (selected == OPTION) onList = true }, after = { inRow.remove() })
        hook(tap, after = after@{ p ->
            if (selected != OPTION || inRow.get() != true) return@after
            val pkg = (p.args[0] as ApplicationInfo).packageName
            val context = AndroidAppHelper.currentApplication()
            val type = tap.returnType
            val original = p.result!!
            p.result = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { me, m, args ->
                if (m.declaringClass == Any::class.java) return@newProxyInstance identity(me, m, args)
                if (SystemClock.uptimeMillis() - firedAt < 600) {
                    firedAt = 0L
                    XposedBridge.log("NothingTweaks: [ModuleList] long press on $pkg")
                    openManager(context, pkg)
                    return@newProxyInstance null
                }
                val intent = runCatching { target(context.packageManager, pkg) }.getOrNull()
                    ?: run {
                        onList = false // no UI: App info
                        return@newProxyInstance call(m, original, args)
                    }
                runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                null
            }
        })
    }

    @Volatile private var currentSpa: Activity? = null

    private fun savedOrder(): List<String> = runCatching {
        AndroidAppHelper.currentApplication().contentResolver
            .call(ModuleRoot.SCOPE_URI, "order", null, null)?.getString("order")
    }.getOrNull()?.split(',')?.filter { it.isNotEmpty() }.orEmpty()

    /** A list entry wraps the record whose a() returns the ApplicationInfo. */
    private fun packageOf(entry: Any): String? = entry.javaClass.declaredFields.firstNotNullOfOrNull { field ->
        field.isAccessible = true
        val record = field.get(entry) ?: return@firstNotNullOfOrNull null
        runCatching { (XposedHelpers.callMethod(record, "a") as? ApplicationInfo)?.packageName }.getOrNull()
    }

    private var hasManagerButton = false

    /** Puzzle piece button left of the search icon; it opens the Vector/LSPosed manager. */
    private fun addManagerButton(cl: ClassLoader) {
        val search = method(cl, "com.android.settingslib.spa.widget.scaffold.h", "p", FN + 0, COMPOSER, "int")
        val button = method(cl, "androidx.compose.material3.e0", "a", FN + 0, "androidx.compose.ui.u", "boolean",
            "androidx.compose.material3.a0", "androidx.compose.foundation.interaction.m",
            "androidx.compose.ui.graphics.O0", FN + 2, COMPOSER, "int", "int")
        val icon = method(cl, "androidx.compose.material3.f0", "b", "androidx.compose.ui.graphics.painter.c",
            "java.lang.String", "androidx.compose.ui.u", "long", COMPOSER, "int", "int")
        val painter = cl.loadClass("k3.j").getConstructor(Drawable::class.java) // Drawable as Compose painter
        hasManagerButton = true
        hook(search, before = before@{ p ->
            // odd "changed" = the search button recomposing alone; our button is not part of that scope
            if (!ours || !managerOn || (p.args[2] as Int) and 1 != 0) return@before
            val context = currentSpa ?: return@before
            val drawable = moduleContext().getDrawable(R.drawable.ic_module_list)?.mutate() ?: return@before
            val label = string(R.string.module_open_manager)
            val clickType = button.parameterTypes[0]
            val click = Proxy.newProxyInstance(clickType.classLoader, arrayOf(clickType)) { me, m, args ->
                if (m.declaringClass == Any::class.java) return@newProxyInstance identity(me, m, args)
                openManager(context, "")
                null
            }
            val contentType = button.parameterTypes[6]
            val content = Proxy.newProxyInstance(contentType.classLoader, arrayOf(contentType)) { me, m, args ->
                if (m.declaringClass == Any::class.java) return@newProxyInstance identity(me, m, args)
                // defaults for modifier and tint (0b1100), so the icon follows the theme colour
                runCatching { icon.invoke(null, painter.newInstance(drawable), label, null, 0L, args[0], 0, 12) }
                null
            }
            button.isAccessible = true
            icon.isAccessible = true
            // everything between onClick and content keeps its default (0b111110)
            button.invoke(null, click, null, false, null, null, null, content, p.args[1], 0, 62)
        })
    }

    /** Sees the touches of this one window: a 300 ms still hold becomes a long press. */
    private fun watchHolds(activity: Activity) {
        val original = activity.window.callback ?: return
        activity.window.callback = object : Window.Callback by original {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean =
                runCatching { onTouch(activity, event) }.getOrDefault(false) || original.dispatchTouchEvent(event)
        }
    }

    /** True when the event belongs to a press that already fired and must be swallowed. */
    private fun onTouch(activity: Activity, event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (swallow && action != MotionEvent.ACTION_DOWN) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) swallow = false
            return true
        }
        swallow = false
        val start = down
        if (action == MotionEvent.ACTION_DOWN) {
            cancelHold()
            if (!ours || !longPress || selected != OPTION || !onList) return false
            if (inTopBar(activity, event.y)) return false
            val copy = MotionEvent.obtain(event)
            down = copy
            hold = Runnable { release(activity, copy) }.also { handler.postDelayed(it, 300) }
        } else if (start != null) {
            val slop = ViewConfiguration.get(activity).scaledTouchSlop
            val moved = Math.hypot((event.x - start.x).toDouble(), (event.y - start.y).toDouble()) > slop
            if (action != MotionEvent.ACTION_MOVE || moved) cancelHold()
        }
        return false
    }

    /** An empty package opens the manager's home. Off the main thread: the app may need starting. */
    private fun openManager(context: Context, pkg: String) {
        val app = context.applicationContext
        thread {
            runCatching { app.contentResolver.call(ModuleRoot.SCOPE_URI, "open", pkg, null) }
                .onFailure { XposedBridge.log(it) }
        }
    }

    /** Back, search and menu live in the top bar: holding them must not count as holding a row. */
    private fun inTopBar(activity: Activity, y: Float): Boolean {
        val status = activity.window.decorView.rootWindowInsets
            ?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
        return y < status + 72 * activity.resources.displayMetrics.density
    }

    private fun cancelHold() {
        hold?.let { handler.removeCallbacks(it) }
        hold = null
        down = null
    }

    private fun release(activity: Activity, start: MotionEvent) {
        // Compose cancels the press if the device or tool type differs from the DOWN event,
        // so carry over everything and change only the action and time.
        val props = MotionEvent.PointerProperties().also { start.getPointerProperties(0, it) }
        val coords = MotionEvent.PointerCoords().also { start.getPointerCoords(0, it) }
        val up = MotionEvent.obtain(
            start.downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 1,
            arrayOf(props), arrayOf(coords), start.metaState, start.buttonState,
            start.xPrecision, start.yPrecision, start.deviceId, start.edgeFlags, start.source, start.flags
        )
        cancelHold()
        activity.window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        firedAt = SystemClock.uptimeMillis()
        activity.dispatchTouchEvent(up)
        swallow = true // the real finger is still down
        up.recycle()
    }

    private fun moduleContext(): Context = AndroidAppHelper.currentApplication()
        .createPackageContext("com.souleven.nothingos", Context.CONTEXT_IGNORE_SECURITY)

    private fun string(id: Int): String = moduleContext().getString(id)

    private fun addRow(fragment: Any, cl: ClassLoader) {
        val context = XposedHelpers.callMethod(fragment, "getContext") as? Context ?: return
        val screen = XposedHelpers.callMethod(fragment, "getPreferenceScreen") ?: return
        if (!reported) {
            reported = true
            thread { runCatching { context.contentResolver.call(ModuleRoot.SCOPE_URI, "supported", null, null) } }
        }
        refresh(context) { runCatching { addRow(fragment, cl) }.onFailure { XposedBridge.log(it) } }
        if (!enabled) return
        val app = context.applicationContext
        if (!scanned) {
            scanned = true
            thread { runCatching { ModuleScan.scan(app) }.onFailure { XposedBridge.log(it) } }
        }
        if (ui.findPref(fragment, screen, ROW_KEY) != null) return

        fun create(name: String) = cl.loadClass(name).getConstructor(Context::class.java).newInstance(context)
        val category = create("com.android.settingslib.widget.UntitledPreferenceCategory")
        val row = create("com.nothing.settings.widget.NtHomepagePreference")
        ui.setPrefKey(category, ROW_KEY + "_category")
        ui.setPrefOrder(category, -9999) // right below the Nothing Tweaks card (-10000)
        ui.setPrefKey(row, ROW_KEY)
        ui.setPrefTitle(row, string(R.string.module_list_title))
        ui.setPrefSummary(row, string(R.string.module_list_summary))
        val color = context.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
        moduleContext().getDrawable(R.drawable.ic_module_list)?.mutate()?.let {
            it.setTint(color.getColor(0, 0))
            ui.setPrefIcon(row, it)
        }
        color.recycle()
        ui.findPref(fragment, screen, "top_level_network")?.let {
            val layout = ui.getPrefLayoutResource(it)
            if (layout != 0) ui.setPrefLayoutResource(row, layout)
        }
        ui.addPref(screen, category)
        ui.addPref(category, row)
    }

    private fun call(m: Method, target: Any, args: Array<out Any?>?): Any? = try {
        m.isAccessible = true
        m.invoke(target, *(args ?: emptyArray()))
    } catch (e: InvocationTargetException) {
        throw e.cause ?: e // coroutine cancellation must pass through
    }

    /** equals/hashCode/toString of our proxies: each one is only equal to itself. */
    private fun identity(proxy: Any, method: Method, args: Array<out Any?>?): Any = when (method.name) {
        "equals" -> args?.get(0) === proxy
        "hashCode" -> System.identityHashCode(proxy)
        else -> "NothingTweaksModuleList@" + System.identityHashCode(proxy)
    }

    private fun hideInList(): Boolean = uiMenu &&
        currentSpa?.let { !local(it).getBoolean("show_all_list", true) } == true

    // the Modules page hides screenless modules by default, the normal app list shows them
    private fun modulesOnly(flow: Any, type: Class<*>): Any = filtered(flow, type) { context, info ->
        val showAll = if (ours) local(context).getBoolean("show_all", false) else !hideInList()
        ModuleScan.isModule(context, info) && (showAll || target(context.packageManager, info.packageName) != null)
    }

    private fun filtered(flow: Any, type: Class<*>, keep: (Context, ApplicationInfo) -> Boolean): Any =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { me, collect, a ->
            if (collect.declaringClass == Any::class.java) return@newProxyInstance identity(me, collect, a)
            val real = a[0]!!
            val sink = collect.parameterTypes[0]
            val filtering = Proxy.newProxyInstance(sink.classLoader, arrayOf(sink)) { me, emit, b ->
                if (emit.declaringClass == Any::class.java) return@newProxyInstance identity(me, emit, b)
                val context = AndroidAppHelper.currentApplication()
                val out = runCatching { (b[0] as List<*>).filter { record ->
                    keep(context, XposedHelpers.callMethod(record, "a") as ApplicationInfo)
                } }.getOrElse { XposedBridge.log(it); b[0] as List<*> }
                call(emit, real, arrayOf(out, b[1]))
            }
            call(collect, flow, arrayOf(filtering, a[1]))
        }

    private fun target(pm: PackageManager, pkg: String): Intent? {
        val intent = Intent(Intent.ACTION_MAIN).setPackage(pkg)
            .addCategory("de.robv.android.xposed.category.MODULE_SETTINGS")
        val found = pm.queryIntentActivities(intent, 0).firstOrNull()
            ?: return pm.getLaunchIntentForPackage(pkg)
        return intent.setClassName(pkg, found.activityInfo.name)
    }
}
