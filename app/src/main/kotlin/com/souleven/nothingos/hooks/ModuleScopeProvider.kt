package com.souleven.nothingos.hooks

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import kotlin.concurrent.thread

/** Lets the Settings process (system uid) open a module's scope page with this app's root grant. */
class ModuleScopeProvider : ContentProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val caller = Binder.getCallingUid()
        if (caller != Process.SYSTEM_UID && caller != Process.myUid()) return null
        if (method == "root") {
            val granted = runCatching {
                Runtime.getRuntime().exec(arrayOf("su", "-c", "id")).waitFor() == 0
            }.getOrDefault(false)
            return Bundle().apply { putBoolean("granted", granted) }
        }
        if (method == "order") {
            val saved = context?.getSharedPreferences("module_order", 0)?.getString("order", "")
            val show = context?.getSharedPreferences("module_order", 0)?.getBoolean("show_no_ui", false) == true
            return Bundle().apply {
                putString("order", saved)
                putBoolean("show_no_ui", show)
            }
        }
        if (method == "save_order") {
            context?.getSharedPreferences("module_order", 0)?.edit()?.putString("order", arg.orEmpty())?.apply()
            return null
        }
        if (method == "show_no_ui") {
            context?.getSharedPreferences("module_order", 0)?.edit()?.putBoolean("show_no_ui", arg == "true")?.apply()
            return null
        }
        if (method == "supported") {
            context?.getSharedPreferences("module_order", 0)?.edit()?.putString("supported_on", ModuleSupport.stamp(context!!))?.apply()
            return null
        }
        if (method != "open") return null
        val pkg = arg?.takeIf { it.matches(Regex("[A-Za-z0-9_.]*")) } ?: return null
        val target = if (pkg.isEmpty()) "" else "-d module://$pkg:0" // empty: manager home
        // the wrong manager category would open the real bug report dialog, so detect first
        val script = """
            on() { [ -d /data/adb/modules/${'$'}1 ] && [ ! -f /data/adb/modules/${'$'}1/disable ]; }
            if on zygisk_vector; then c=org.matrix.vector.manager
            elif on zygisk_lsposed; then c=org.lsposed.manager
            else exit 1; fi
            am force-stop com.android.shell
            am start -c ${'$'}c.LAUNCH_MANAGER $target com.android.shell/.BugreportWarningActivity
        """.trimIndent()
        thread { runCatching { Runtime.getRuntime().exec(arrayOf("su", "-c", script)).waitFor() } }
        return null
    }

    override fun onCreate() = true
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
