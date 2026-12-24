package com.souleven.nothingos.hooks

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.souleven.nothingos.R
import kotlin.concurrent.thread

/**
 * Root check for the long-press option. It runs in the app's own process (through the provider),
 * so it behaves the same when the switch is toggled from inside system Settings.
 */
object ModuleRoot {
    val SCOPE_URI: Uri = Uri.parse("content://com.souleven.nothingos.scope")

    fun request(context: Context, onGranted: () -> Unit) {
        thread {
            val granted = runCatching {
                context.contentResolver.call(SCOPE_URI, "root", null, null)?.getBoolean("granted") == true
            }.getOrDefault(false)
            Handler(Looper.getMainLooper()).post {
                if (granted) {
                    onGranted()
                } else {
                    val module = context.createPackageContext("com.souleven.nothingos", 0)
                    Toast.makeText(context, module.getString(R.string.toast_root_required), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
