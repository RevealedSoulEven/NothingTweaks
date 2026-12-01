package com.souleven.nothingos.ui

import android.app.Dialog
import android.content.Context
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Process
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.souleven.nothingos.R
import com.souleven.nothingos.hooks.IconPackScope
import com.souleven.nothingos.hooks.RemotePreferenceProvider
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class IconPackAppsDialog : DialogFragment() {
    private var pendingExclusions: MutableSet<String>? = null
    private var refreshPackAvailability: (() -> Unit)? = null
    private var stopPreview: (() -> Unit)? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        pendingExclusions = savedInstanceState?.getStringArrayList(STATE_EXCLUSIONS)?.toMutableSet()

        val context = requireContext()
        val listPrefs = context.getSharedPreferences(PREFS_LIST_UI, Context.MODE_PRIVATE)
        var filterNative = listPrefs.getBoolean(KEY_FILTER_NATIVE, false)
        var iconPackInstalled = IconPackScope.isNothingIconInstalled(context.packageManager)
        val prefs = RemotePreferenceProvider.getDeviceProtectedPrefs(context)
        val currentScope = IconPackScope.read { key, default -> prefs.getString(key, default) ?: default }
        val view = layoutInflater.inflate(R.layout.dialog_icon_pack_apps, null)
        val toolbar = view.findViewById<MaterialToolbar>(R.id.icon_pack_apps_toolbar)
        val search = view.findViewById<TextInputEditText>(R.id.search_edit_text)
        val recycler = view.findViewById<RecyclerView>(R.id.apps_recycler_view)
        val empty = view.findViewById<TextView>(R.id.no_apps_found)
        val progress = view.findViewById<View>(R.id.apps_loading)
        val listContainer = view.findViewById<View>(R.id.apps_list_container)
        listContainer.applyAppPickerListHeight(requireActivity())
        val collator = Collator.getInstance(resources.configuration.locales[0])
        val nameOrder = compareBy<AppItem, String>(collator) { it.label }.thenBy { it.packageName }
        var apps = emptyList<AppItem>()
        var editablePackages = emptySet<String>()
        var loadFailed = false

        lateinit var adapter: AppPickerAdapter
        fun updateEmptyState() {
            empty.visibility = if (progress.visibility != View.VISIBLE && adapter.isListEmpty()) View.VISIBLE else View.GONE
            empty.setText(if (loadFailed) R.string.icon_pack_load_error else R.string.no_apps_found)
        }

        fun updateApps() {
            apps = buildIconPackRows(apps, pendingExclusions.orEmpty(), iconPackInstalled)
            adapter.updateApps(
                if (filterNative) apps.filter { it.monochrome != MonochromeState.REQUIRES_ICON_PACK } else apps
            )
            updateEmptyState()
        }

        fun updateAvailableApps() {
            editablePackages = apps.asSequence()
                .filter { it.canUseMonochrome(iconPackInstalled) }
                .map { it.packageName }
                .toSet()
            toolbar.menu.setGroupEnabled(R.id.icon_pack_bulk_actions, editablePackages.isNotEmpty())
            updateApps()
        }

        adapter = AppPickerAdapter(emptyList()) { app ->
            val exclusions = pendingExclusions ?: return@AppPickerAdapter
            if (app.packageName !in editablePackages) return@AppPickerAdapter
            if (!exclusions.add(app.packageName)) exclusions.remove(app.packageName)
            updateApps()
        }
        recycler.layoutManager = LinearLayoutManager(context)
        recycler.itemAnimator = null
        recycler.adapter = adapter
        search.addTextChangedListener { value ->
            adapter.filter(value?.toString().orEmpty())
            updateEmptyState()
        }

        var previewOn = false
        fun setupPreview(button: View) {
            val image = button as? ImageButton
            fun applyPreview() {
                adapter.setMonochromePreview(previewOn)
                image?.setImageResource(
                    if (previewOn) R.drawable.ic_icon_pack_preview else R.drawable.ic_icon_pack_preview_off
                )
                button.contentDescription = context.getString(
                    if (previewOn) R.string.icon_pack_preview_off else R.string.icon_pack_preview
                )
            }
            stopPreview = {
                if (previewOn) {
                    previewOn = false
                    applyPreview()
                }
            }
            button.setOnClickListener {
                previewOn = !previewOn
                applyPreview()
            }
        }

        toolbar.menu.findItem(R.id.icon_pack_filter_native).isChecked = filterNative
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.icon_pack_select_all -> pendingExclusions?.addAll(editablePackages)
                R.id.icon_pack_deselect_all -> pendingExclusions?.removeAll(editablePackages)
                R.id.icon_pack_filter_native -> {
                    filterNative = !filterNative
                    item.isChecked = filterNative
                    listPrefs.edit().putBoolean(KEY_FILTER_NATIVE, filterNative).apply()
                }
                else -> return@setOnMenuItemClickListener false
            }
            updateApps()
            true
        }

        refreshPackAvailability = {
            val installed = IconPackScope.isNothingIconInstalled(context.packageManager)
            if (iconPackInstalled != installed) {
                iconPackInstalled = installed
                updateAvailableApps()
            }
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setBackground(ContextCompat.getDrawable(context, R.drawable.dialog_background))
            .setView(view)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val exclusions = pendingExclusions ?: return@setPositiveButton
                RemotePreferenceProvider.putPrefString(
                    context,
                    IconPackScope.KEY_EXCLUDED_PACKAGES,
                    IconPackScope.encode(exclusions)
                )
            }
            .create()
            .glass()
        progress.visibility = View.VISIBLE
        dialog.setOnShowListener {
            dialog.setOnShowListener(null)
            toolbar.post {
                toolbar.menu.findItem(R.id.icon_pack_preview).actionView?.let { setupPreview(it) }
            }
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            save.isEnabled = false
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) { runCatching { loadApps(context) } }
                progress.visibility = View.GONE
                loadFailed = result.isFailure
                apps = result.getOrDefault(emptyList()).sortedWith(nameOrder)
                if (!loadFailed) {
                    pendingExclusions = pendingExclusions ?: currentScope.excludedPackages.toMutableSet()
                    save.isEnabled = true
                }
                iconPackInstalled = IconPackScope.isNothingIconInstalled(context.packageManager)
                updateAvailableApps()
            }
        }
        return dialog
    }

    override fun onResume() {
        super.onResume()
        refreshPackAvailability?.invoke()
    }

    override fun onPause() {
        stopPreview?.invoke()
        super.onPause()
    }

    override fun onDestroyView() {
        refreshPackAvailability = null
        stopPreview?.invoke()
        stopPreview = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingExclusions?.let { outState.putStringArrayList(STATE_EXCLUSIONS, ArrayList(it)) }
    }

    private fun loadApps(context: Context): List<AppItem> {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val iconDensity = context.resources.displayMetrics.densityDpi
        val darkMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val backgroundColor = if (darkMode) Color.BLACK else Color.WHITE
        val foregroundColor = if (darkMode) Color.WHITE else Color.BLACK
        return launcherApps.getActivityList(null, Process.myUserHandle())
            .groupBy { it.componentName.packageName }
            .map { (packageName, activities) ->
                val first = activities.first()
                val firstIcon = first.getIcon(iconDensity)
                val nativeLayer = (firstIcon as? AdaptiveIconDrawable)?.monochrome
                    ?: activities.asSequence().drop(1)
                        .mapNotNull { (it.getIcon(iconDensity) as? AdaptiveIconDrawable)?.monochrome }
                        .firstOrNull()
                val nativePreview = nativeLayer?.let { layer ->
                    val foreground = (layer.constantState?.newDrawable(context.resources) ?: layer).mutate()
                    foreground.setTint(foregroundColor)
                    AdaptiveIconDrawable(ColorDrawable(backgroundColor), foreground)
                }
                AppItem(first.label.toString(), packageName, firstIcon, nativeMonochromeIcon = nativePreview)
            }
    }

    companion object {
        private const val STATE_EXCLUSIONS = "exclusions"
        private const val PREFS_LIST_UI = "icon_pack_list_ui"
        private const val KEY_FILTER_NATIVE = "filter_native"
    }
}

private fun AppItem.canUseMonochrome(iconPackInstalled: Boolean): Boolean =
    iconPackInstalled || nativeMonochromeIcon != null

internal fun buildIconPackRows(
    apps: List<AppItem>,
    exclusions: Set<String>,
    iconPackInstalled: Boolean
): List<AppItem> = apps.map { app ->
    val state = when {
        !app.canUseMonochrome(iconPackInstalled) -> MonochromeState.REQUIRES_ICON_PACK
        app.packageName in exclusions -> MonochromeState.DISABLED
        else -> MonochromeState.ENABLED
    }
    app.copy(monochrome = state)
}
