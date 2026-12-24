package com.souleven.nothingos.hooks

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import java.text.Collator

/** Installed modules for the order dialog. APKs are only opened again when they change. */
object ModuleScan {
    class Module(val pkg: String, val label: String, val icon: Drawable, val hasUi: Boolean)

    @Volatile
    var last: List<Module>? = null
        private set

    fun isModule(context: Context, app: ApplicationInfo): Boolean {
        val cache = context.getSharedPreferences("nt_module_scan", Context.MODE_PRIVATE)
        val key = "${app.packageName}|${app.sourceDir}" // the path changes on every update
        if (cache.contains(key)) return cache.getBoolean(key, false)
        val verdict = ModuleListHooks.looksLikeModule(context.packageManager, app.packageName) ?: return false
        cache.edit().putBoolean(key, verdict).apply()
        return verdict
    }

    @Synchronized
    fun scan(context: Context): List<Module> {
        val pm = context.packageManager
        val collator = Collator.getInstance()
        val found = pm.getInstalledApplications(0).filter { app ->
            isModule(context, app)
        }.map { app ->
            Module(app.packageName, app.loadLabel(pm).toString(), app.loadIcon(pm), hasUi(pm, app.packageName))
        }.sortedWith { a, b -> collator.compare(a.label, b.label) }
        last = found
        return found
    }

    private fun hasUi(pm: PackageManager, pkg: String): Boolean {
        val settings = Intent(Intent.ACTION_MAIN).setPackage(pkg)
            .addCategory("de.robv.android.xposed.category.MODULE_SETTINGS")
        return pm.queryIntentActivities(settings, 0).isNotEmpty() || pm.getLaunchIntentForPackage(pkg) != null
    }
}
