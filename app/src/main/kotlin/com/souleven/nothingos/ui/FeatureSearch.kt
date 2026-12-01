package com.souleven.nothingos.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.XmlResourceParser
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.addTextChangedListener
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.souleven.nothingos.R
import org.xmlpull.v1.XmlPullParser

internal data class FeatureEntry(
    val key: String,
    val title: String,
    val summary: String,
    val categoryKey: String,
    val categoryTitle: String
)

private fun readAttr(context: Context, parser: XmlResourceParser, name: String): String? {
    for (index in 0 until parser.attributeCount) {
        if (parser.getAttributeName(index) != name) continue
        val resId = parser.getAttributeResourceValue(index, 0)
        if (resId != 0) {
            return try {
                context.getString(resId)
            } catch (_: Throwable) {
                null
            }
        }
        return parser.getAttributeValue(index)
    }
    return null
}

internal fun loadFeatureEntries(context: Context): List<FeatureEntry> {
    val entries = mutableListOf<FeatureEntry>()
    val parser = context.resources.getXml(R.xml.preferences)
    var categoryKey = ""
    var categoryTitle = ""
    try {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                if (parser.name == "PreferenceCategory") {
                    categoryKey = readAttr(context, parser, "key").orEmpty()
                    categoryTitle = readAttr(context, parser, "title").orEmpty()
                } else if (parser.name != "PreferenceScreen" && categoryKey.isNotEmpty()) {
                    val key = readAttr(context, parser, "key")
                    val title = readAttr(context, parser, "title").orEmpty()
                    if (key != null && title.isNotEmpty()) {
                        entries += FeatureEntry(
                            key = key,
                            title = title,
                            summary = readAttr(context, parser, "summary").orEmpty(),
                            categoryKey = categoryKey,
                            categoryTitle = categoryTitle
                        )
                    }
                }
            }
            event = parser.next()
        }
    } finally {
        parser.close()
    }
    return entries
}

private class FeatureSearchAdapter(
    private val onSelected: (FeatureEntry) -> Unit
) : RecyclerView.Adapter<FeatureSearchAdapter.Holder>() {

    private var items: List<FeatureEntry> = emptyList()

    fun submit(newItems: List<FeatureEntry>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_feature_search, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

    override fun getItemCount(): Int = items.size

    inner class Holder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val title = itemView.findViewById<TextView>(R.id.feature_title)
        private val summary = itemView.findViewById<TextView>(R.id.feature_summary)
        private val category = itemView.findViewById<TextView>(R.id.feature_category)

        fun bind(entry: FeatureEntry) {
            title.text = entry.title
            summary.text = entry.summary
            summary.visibility = if (entry.summary.isBlank()) View.GONE else View.VISIBLE
            category.text = entry.categoryTitle
            category.visibility = if (entry.categoryTitle.isBlank()) View.GONE else View.VISIBLE
            itemView.setOnClickListener { onSelected(entry) }
        }
    }
}

@Suppress("DEPRECATION")
internal fun showFeatureSearch(activity: Activity, onSelected: (FeatureEntry) -> Unit): Dialog {
    val view = LayoutInflater.from(activity).inflate(R.layout.dialog_feature_search, null)
    val search = view.findViewById<TextInputEditText>(R.id.search_edit_text)
    val recycler = view.findViewById<RecyclerView>(R.id.feature_results_recycler)
    val empty = view.findViewById<TextView>(R.id.no_features_found)
    val container = view.findViewById<View>(R.id.feature_results_container)
    container.applyAppPickerListHeight(activity)

    val entries = loadFeatureEntries(activity)
    var dialog: Dialog? = null
    val adapter = FeatureSearchAdapter { entry ->
        dialog?.dismiss()
        onSelected(entry)
    }
    recycler.layoutManager = LinearLayoutManager(activity)
    recycler.itemAnimator = null
    recycler.adapter = adapter

    fun filter(raw: String) {
        val query = raw.trim().lowercase()
        val results = if (query.isEmpty()) {
            emptyList()
        } else {
            entries.filter {
                it.title.lowercase().contains(query) ||
                    it.summary.lowercase().contains(query) ||
                    it.categoryTitle.lowercase().contains(query)
            }
        }
        adapter.submit(results)
        recycler.scrollToPosition(0)
        empty.visibility = if (query.isNotEmpty() && results.isEmpty()) View.VISIBLE else View.GONE
    }

    search.addTextChangedListener { filter(it?.toString().orEmpty()) }
    filter("")

    val built = MaterialAlertDialogBuilder(activity)
        .setBackground(ContextCompat.getDrawable(activity, R.drawable.dialog_background))
        .setTitle(R.string.search_features)
        .setView(view)
        .setNegativeButton(android.R.string.cancel, null)
        .create()
        .glass()

    built.window?.setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
    )
    dialog = built
    built.show()
    search.requestFocus()
    return built
}
