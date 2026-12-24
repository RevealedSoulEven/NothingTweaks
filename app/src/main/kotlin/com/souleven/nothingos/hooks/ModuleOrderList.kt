package com.souleven.nothingos.hooks

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.souleven.nothingos.R
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Drag-to-reorder list of installed modules, shown inside a dialog. It only uses framework views,
 * so the same list works in the app and in the Settings process.
 */
class ModuleOrderList(ctx: Context, color: Int? = null) : ScrollView(ctx) {
    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val dp = context.resources.displayMetrics.density
    private val textColor = color ?: context.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
        .let { a -> a.getColor(0, 0).also { a.recycle() } }

    private val writer = Executors.newSingleThreadExecutor() // keeps the writes in order
    private var hiddenNoUi = emptyList<String>()
    private val showNoUi = CheckBox(context)

    init {
        val module = context.createPackageContext("com.souleven.nothingos", 0)
        showNoUi.text = module.getString(R.string.module_list_show_no_ui)
        showNoUi.setTextColor(textColor)
        showNoUi.buttonTintList = ColorStateList.valueOf(textColor)
        showNoUi.setOnClickListener {
            val checked = showNoUi.isChecked.toString()
            writer.execute {
                context.contentResolver.call(ModuleRoot.SCOPE_URI, "show_no_ui", checked, null)
                post { load() }
            }
        }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), 0, 0, 0)
            addView(showNoUi)
            addView(rows)
        })
        load()
    }

    fun reset() {
        save("")
        writer.execute { post { load() } }
    }

    private fun save(order: String) {
        val all = if (order.isEmpty()) order else (order.split(',') + hiddenNoUi).joinToString(",")
        writer.execute { context.contentResolver.call(ModuleRoot.SCOPE_URI, "save_order", all, null) }
    }

    private fun show(found: List<ModuleScan.Module>, order: List<String>, showAll: Boolean) {
        val sorted = found.sortedBy { m -> order.indexOf(m.pkg).let { if (it < 0) Int.MAX_VALUE else it } }
        showNoUi.isChecked = showAll
        hiddenNoUi = if (showAll) emptyList() else sorted.filter { !it.hasUi }.map { it.pkg }
        rows.removeAllViews()
        sorted.filter { showAll || it.hasUi }.forEach { m ->
            rows.addView(row(m.pkg, m.label, ImageView(context).apply { setImageDrawable(m.icon) }))
        }
    }

    private fun load() {
        thread {
            val saved = context.contentResolver.call(ModuleRoot.SCOPE_URI, "order", null, null as Bundle?)
            val order = saved?.getString("order").orEmpty().split(',')
            val showAll = saved?.getBoolean("show_no_ui") == true
            // draw what we already know at once, then refresh
            ModuleScan.last?.let { known -> post { show(known, order, showAll) } }
            val found = ModuleScan.scan(context)
            post { show(found, order, showAll) }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun row(pkg: String, label: String, icon: ImageView): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = pkg
            setPadding((24 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
        }
        val handle = TextView(context).apply {
            text = "≡"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(textColor)
        }
        row.addView(icon, LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt()))
        row.addView(TextView(context).apply {
            text = label
            textSize = 16f
            setTextColor(textColor)
            setPadding((16 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(handle, LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt()))
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    requestDisallowInterceptTouchEvent(true)
                    row.alpha = 0.6f
                }
                MotionEvent.ACTION_MOVE -> drag(row, event.rawY)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    row.alpha = 1f
                    save((0 until rows.childCount).joinToString(",") { rows.getChildAt(it).tag as String })
                }
            }
            true
        }
        return row
    }

    private fun drag(row: View, rawY: Float) {
        val location = IntArray(2)
        rows.getLocationOnScreen(location)
        val target = ((rawY - location[1]) / row.height).toInt().coerceIn(0, rows.childCount - 1)
        // move the neighbours, not the touched row: removing it would cancel the gesture
        var index = rows.indexOfChild(row)
        while (target != index) {
            val step = if (target > index) 1 else -1
            val other = rows.getChildAt(index + step)
            rows.removeViewAt(index + step)
            rows.addView(other, index)
            index += step
        }
        getLocationOnScreen(location)
        if (rawY < location[1] + row.height) scrollBy(0, -(8 * dp).toInt())
        if (rawY > location[1] + height - row.height) scrollBy(0, (8 * dp).toInt())
    }

    companion object {
        /** Same plain dialog the embedded settings screen uses for its other pickers. */
        fun showInSettings(activity: Context) {
            val module = activity.createPackageContext("com.souleven.nothingos", 0)
            val list = ModuleOrderList(activity)
            val dialog = AlertDialog.Builder(activity)
                .setTitle(module.getString(R.string.module_order_title))
                .setView(list)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(module.getString(R.string.module_order_reset), null)
                .show()
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { list.reset() }
        }
    }
}
