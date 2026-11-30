package com.souleven.nothingos.ui

import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.souleven.nothingos.R

private data class Category(val key: String, @StringRes val title: Int, @DrawableRes val icon: Int)

private val sections = listOf(
    R.string.menu_interface to listOf(
        Category("cat_statusbar", R.string.cat_statusbar, R.drawable.menu_ic_statusbar),
        Category("cat_clock", R.string.cat_clock, R.drawable.menu_ic_clock),
        Category("cat_network_traffic", R.string.cat_network_traffic, R.drawable.menu_ic_network),
        Category("cat_navigation", R.string.cat_navigation, R.drawable.menu_ic_navigation),
        Category("cat_lockscreen", R.string.cat_lockscreen, R.drawable.menu_ic_lockscreen)
    ),
    R.string.menu_device to listOf(
        Category("cat_battery", R.string.cat_battery, R.drawable.menu_ic_battery),
        Category("cat_fingerprint", R.string.cat_fingerprint, R.drawable.menu_ic_fingerprint),
        Category("cat_features", R.string.cat_features, R.drawable.menu_ic_features),
        Category("category_system", R.string.category_system, R.drawable.menu_ic_system)
    ),
    R.string.menu_tools to listOf(
        Category("cat_capture", R.string.cat_capture, R.drawable.menu_ic_capture),
        Category("cat_ai_misc", R.string.cat_ai_misc, R.drawable.menu_ic_ai_misc),
        Category("cat_settings_integration", R.string.cat_settings_integration, R.drawable.menu_ic_settings_integration)
    )
)

internal fun bindCategoryMenu(container: LinearLayout, openCategory: (String) -> Unit) {
    val inflater = LayoutInflater.from(container.context)
    val display = Fonts.display(container.context)
    for ((heading, categories) in sections) {
        val section = inflater.inflate(R.layout.menu_section, container, false)
        section.findViewById<TextView>(R.id.section_heading).apply {
            typeface = display
            setText(heading)
        }
        val rows = section.findViewById<LinearLayout>(R.id.section_rows)
        for (category in categories) {
            val row = inflater.inflate(R.layout.menu_category_row, rows, false)
            row.findViewById<ImageView>(R.id.category_icon).setImageResource(category.icon)
            row.findViewById<TextView>(R.id.category_title).apply {
                typeface = display
                setText(category.title)
            }
            row.setOnClickListener { openCategory(category.key) }
            rows.addView(row)
        }
        container.addView(section)
    }
}
