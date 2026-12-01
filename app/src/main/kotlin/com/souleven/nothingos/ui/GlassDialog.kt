package com.souleven.nothingos.ui

import android.app.Dialog
import android.content.DialogInterface
import android.os.Build
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnAttach
import com.souleven.nothingos.R

object GlassDialog {
    fun apply(dialog: Dialog) {
        val context = dialog.context
        val window = dialog.window ?: return
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.setBackgroundBlurRadius((14f * context.resources.displayMetrics.density).toInt())
        }

        window.decorView.doOnAttach {
            dialog.findViewById<TextView>(com.google.android.material.R.id.alertTitle)?.apply {
                typeface = Fonts.display(context)
                setTextColor(context.getColor(R.color.menu_ink))
            }
            (dialog as? AlertDialog)?.let { alert ->
                val body = Fonts.body(context)
                alert.getButton(DialogInterface.BUTTON_POSITIVE)?.typeface = body
                alert.getButton(DialogInterface.BUTTON_NEGATIVE)?.typeface = body
                alert.getButton(DialogInterface.BUTTON_NEUTRAL)?.typeface = body
            }
        }
    }
}

fun <T : Dialog> T.glass(): T = apply { GlassDialog.apply(this) }
