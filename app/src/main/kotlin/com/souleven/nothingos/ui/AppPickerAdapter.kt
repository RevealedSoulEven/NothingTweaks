package com.souleven.nothingos.ui

import android.app.Activity
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import com.souleven.nothingos.R

internal enum class MonochromeState { ENABLED, DISABLED, REQUIRES_ICON_PACK }

internal data class AppItem(
    val label: String,
    val packageName: String,
    val icon: Drawable?,
    val monochrome: MonochromeState? = null,
    val nativeMonochromeIcon: Drawable? = null
)

internal class AppPickerAdapter(
    apps: List<AppItem>,
    private val onAppSelected: (AppItem) -> Unit
) : RecyclerView.Adapter<AppPickerAdapter.ViewHolder>() {

    private var allApps = apps
    private var filteredApps = apps
    private var query = ""
    private var previewActive = false

    fun updateApps(apps: List<AppItem>) {
        allApps = apps
        filter(query)
    }

    fun filter(query: String) {
        this.query = query
        val q = query.trim().lowercase()
        val previous = filteredApps
        val matching = if (q.isEmpty()) {
            allApps
        } else {
            allApps.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
        filteredApps = matching
        if (previous.size == matching.size &&
            previous.indices.all { previous[it].packageName == matching[it].packageName }
        ) {
            matching.forEachIndexed { index, app ->
                if (app != previous[index]) notifyItemChanged(index)
            }
        } else {
            notifyDataSetChanged()
        }
    }

    fun setMonochromePreview(active: Boolean) {
        if (previewActive == active) return
        previewActive = active
        notifyItemRangeChanged(0, itemCount)
    }

    fun isListEmpty(): Boolean = filteredApps.isEmpty()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app_picker, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val app = filteredApps[position]
        holder.bind(app)
    }

    override fun getItemCount(): Int = filteredApps.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val iconView = itemView.findViewById<ImageView>(R.id.app_icon)
        private val labelView = itemView.findViewById<TextView>(R.id.app_label)
        private val packageView = itemView.findViewById<TextView>(R.id.app_package)
        private val monochromeRequirement = itemView.findViewById<TextView>(R.id.app_monochrome_requirement)
        private val checkbox = itemView.findViewById<MaterialCheckBox>(R.id.app_selected)

        fun bind(app: AppItem) {
            val showPreview = previewActive && app.monochrome == MonochromeState.ENABLED
            val preview = if (showPreview) app.nativeMonochromeIcon else null
            iconView.colorFilter = if (showPreview && preview == null) GRAYSCALE_PREVIEW else null
            iconView.setImageDrawable(preview ?: app.icon)
            labelView.text = app.label
            packageView.text = app.packageName

            val requiresPack = app.monochrome == MonochromeState.REQUIRES_ICON_PACK
            monochromeRequirement.visibility = if (requiresPack) View.VISIBLE else View.GONE
            checkbox.visibility = if (app.monochrome == null) View.GONE else View.VISIBLE
            checkbox.isEnabled = !requiresPack
            checkbox.isChecked = app.monochrome == MonochromeState.DISABLED ||
                app.monochrome == MonochromeState.REQUIRES_ICON_PACK
            checkbox.contentDescription = app.label
            if (requiresPack) {
                itemView.setOnClickListener(null)
                checkbox.setOnClickListener(null)
            } else {
                itemView.setOnClickListener { onAppSelected(app) }
                checkbox.setOnClickListener { onAppSelected(app) }
            }
            itemView.isClickable = !requiresPack
        }
    }

    private companion object {
        val GRAYSCALE_PREVIEW = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    }
}

internal fun View.applyAppPickerListHeight(activity: Activity?) {
    val metrics = resources.displayMetrics
    val density = metrics.density
    val insets = activity?.window?.decorView?.rootWindowInsets
    val systemBars = insets?.getInsets(WindowInsets.Type.systemBars())?.let { it.top + it.bottom } ?: 0
    val reserved = (320 * density).toInt() + systemBars
    layoutParams = layoutParams.apply {
        height = (metrics.heightPixels - reserved)
            .coerceIn((200 * density).toInt(), (440 * density).toInt())
    }
}
