package com.souleven.nothingos.hooks

import android.content.Context
import android.os.Build

/** The hooks report which Settings build they matched; any update makes that report stale. */
object ModuleSupport {
    fun stamp(context: Context): String = Build.FINGERPRINT + "|" + runCatching {
        context.packageManager.getPackageInfo("com.android.settings", 0).lastUpdateTime
    }.getOrDefault(0L)
}
