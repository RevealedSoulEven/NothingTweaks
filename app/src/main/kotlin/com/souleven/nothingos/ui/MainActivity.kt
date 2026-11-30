package com.souleven.nothingos.ui

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.animation.DecelerateInterpolator
import android.view.View
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import androidx.core.view.updatePadding
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.souleven.nothingos.ModuleStatus
import com.souleven.nothingos.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var menuAir: MenuAirView
    private var expandedHeaderHeight = 0
    private var homeHeaderExpanded = true
    private var showingDetailHeader = false
    private var homePanels: List<View> = emptyList()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (::menuAir.isInitialized) menuAir.observeTouch(event)
        return super.dispatchTouchEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applyMainPageTypefaces()

        val appBar = findViewById<AppBarLayout>(R.id.app_bar)
        val header = findViewById<CollapsingToolbarLayout>(R.id.collapsing_toolbar)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        // Keep the fabric visible underneath Material's pinned toolbar at every scroll offset.
        appBar.background = null
        header.contentScrim = null
        header.statusBarScrim = null
        toolbar.background = null
        expandedHeaderHeight = header.layoutParams.height
        homeHeaderExpanded = savedInstanceState?.getBoolean("home_header_expanded", true) ?: true
        toolbar.inflateMenu(R.menu.main_menu)
        toolbar.post { toolbar.findViewById<View>(R.id.action_restart)?.setBackgroundResource(R.drawable.menu_toolbar_lens) }

        CoroutineScope(Dispatchers.Main).launch {
            val hasRoot = withContext(Dispatchers.IO) {
                try {
                    val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
                    process.waitFor() == 0
                } catch (e: Exception) {
                    false
                }
            }
            if (hasRoot) {
                toolbar.setOnMenuItemClickListener { item ->
                    if (item.itemId == R.id.action_restart) {
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                Runtime.getRuntime().exec(arrayOf("su", "-c", "pkill systemui; pkill launcher; pkill -f com.google.android.inputmethod.latin"))
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }
                        true
                    } else false
                }
            } else {
                toolbar.setOnMenuItemClickListener { item ->
                    if (item.itemId == R.id.action_restart) {
                        Toast.makeText(this@MainActivity, R.string.toast_root_required, Toast.LENGTH_SHORT).show()
                        true
                    } else false
                }
            }
        }

        applyInsets()
        bindFooter()
        val sections = findViewById<LinearLayout>(R.id.menu_sections)
        bindCategoryMenu(sections, ::openCategory)
        menuAir = findViewById(R.id.menu_air)
        homePanels = sections.children.map { it.findViewById<View>(R.id.section_rows) }.toList()
        menuAir.followPanels(findViewById(R.id.content_scroll), { homePanels })
        appBar.addOnOffsetChangedListener(
            AppBarLayout.OnOffsetChangedListener { _, offset -> menuAir.onHeaderOffsetChanged(offset) }
        )
        WindowCompat.getInsetsController(window, findViewById<View>(R.id.root)).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        supportFragmentManager.addOnBackStackChangedListener { updateMenuVisibility(animate = true) }
        updateMenuVisibility(animate = false)
        if (savedInstanceState == null) {
            reveal(findViewById(R.id.status_card))
        }
    }

    private fun openCategory(key: String) {
        val manager = supportFragmentManager
        val home = findViewById<View>(R.id.content_scroll)
        if (manager.isStateSaved || home.visibility != View.VISIBLE) return
        val appBar = findViewById<AppBarLayout>(R.id.app_bar)
        homeHeaderExpanded = -appBar.top * 2 <= appBar.totalScrollRange
        home.visibility = View.GONE
        val detail = SettingsFragment().apply {
            arguments = Bundle().apply { putString(SettingsFragment.ARG_CATEGORY, key) }
        }
        manager.beginTransaction()
            .setReorderingAllowed(true)
            .replace(R.id.settings_container, detail)
            .addToBackStack(key)
            .commit()
    }

    private fun updateMenuVisibility(animate: Boolean) {
        val detailOpen = supportFragmentManager.backStackEntryCount > 0
        val home = findViewById<View>(R.id.content_scroll)
        val detail = findViewById<View>(R.id.settings_container)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        home.visibility = if (detailOpen) View.GONE else View.VISIBLE
        detail.visibility = if (detailOpen) View.VISIBLE else View.GONE
        // The fabric is the backdrop for both the menu and the category screens.
        menuAir.visibility = View.VISIBLE
        if (detailOpen) {
            // Every preference card is its own pane of glass: hand the live row views to the
            // fabric shader so they refract exactly like the home page cards.
            val detailFragment = supportFragmentManager.findFragmentById(R.id.settings_container) as? SettingsFragment
            menuAir.followPanels(detailFragment?.listView, { detailFragment?.glassRows().orEmpty() }, true)
        } else {
            menuAir.followPanels(home, { homePanels })
        }
        val header = findViewById<CollapsingToolbarLayout>(R.id.collapsing_toolbar)
        if (detailOpen != showingDetailHeader) {
            showingDetailHeader = detailOpen
            header.isTitleEnabled = !detailOpen
            val params = header.layoutParams
            params.height = if (detailOpen) toolbar.layoutParams.height else expandedHeaderHeight
            header.layoutParams = params
            // Category screens show their own large heading in the list, so the pinned
            // toolbar only needs the back arrow.
            toolbar.title = null
            if (!detailOpen) header.title = getString(R.string.app_name)
            findViewById<AppBarLayout>(R.id.app_bar).setExpanded(detailOpen || homeHeaderExpanded, false)
        }
        if (detailOpen) {
            toolbar.setNavigationIcon(R.drawable.menu_ic_back)
            toolbar.setNavigationContentDescription(androidx.appcompat.R.string.abc_action_bar_up_description)
        } else {
            toolbar.navigationIcon = null
            toolbar.navigationContentDescription = null
        }
        if (animate && detailOpen) reveal(detail)
    }

    private fun reveal(view: View) {
        view.animate().cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.alpha = 1f
            view.translationY = 0f
            return
        }
        view.alpha = 0f
        view.translationY = 10f * resources.displayMetrics.density
        view.animate().alpha(1f).translationY(0f)
            .setDuration(240)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("home_header_expanded", homeHeaderExpanded)
    }

    override fun onResume() {
        super.onResume()
        // Re-check on resume so toggling the module in LSPosed is reflected without a
        // full app restart being strictly necessary.
        bindStatusBanner()
    }

    private fun applyInsets() {
        val root = findViewById<View>(R.id.root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            root.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    /**
     * ModuleStatus.isModuleActive() is compiled to return false; MainHook overrides it to
     * true when the module is genuinely loaded. Anything else would be guesswork.
     */
    private fun bindStatusBanner() {
        val active = try {
            ModuleStatus.isModuleActive()
        } catch (t: Throwable) {
            false
        }

        findViewById<TextView>(R.id.status_title).setText(
            if (active) R.string.status_active else R.string.status_inactive
        )
        findViewById<TextView>(R.id.status_desc).setText(
            if (active) R.string.status_active_desc else R.string.status_inactive_desc
        )
        val lightColor = if (active) R.color.menu_status_active else R.color.menu_status_inactive
        findViewById<View>(R.id.status_light).backgroundTintList = ColorStateList.valueOf(getColor(lightColor))
    }

    private fun applyMainPageTypefaces() {
        val display = Fonts.display(this)
        val mono = Fonts.mono(this)

        findViewById<TextView>(R.id.status_title).typeface = display
        findViewById<TextView>(R.id.status_desc).typeface = display

        findViewById<TextView>(R.id.footer_dev_header).typeface = mono
        findViewById<TextView>(R.id.footer_dev_name).typeface = display
        findViewById<TextView>(R.id.footer_dev_handle).typeface = display
        findViewById<TextView>(R.id.footer_version).typeface = mono
    }

    private fun bindFooter() {
        val githubUrl = getString(R.string.about_source_url)
        val bugUrl = getString(R.string.about_issue_url)
        val featureUrl = getString(R.string.about_feature_url)
        val devUrl = getString(R.string.about_developer_url)

        fun openUrl(url: String) {
            try {
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (e: Exception) {
                Toast.makeText(this, R.string.toast_browser_unavailable, Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btn_developer_profile)?.setOnClickListener {
            openUrl(devUrl)
        }

        findViewById<View>(R.id.btn_github_project)?.setOnClickListener {
            openUrl(githubUrl)
        }

        findViewById<View>(R.id.btn_report_bug)?.setOnClickListener {
            openUrl(bugUrl)
        }

        findViewById<View>(R.id.btn_request_feature)?.setOnClickListener {
            openUrl(featureUrl)
        }

        try {
            val versionName = packageManager.getPackageInfo(packageName, 0).versionName
            findViewById<TextView>(R.id.footer_version)?.text = getString(R.string.app_version_line, versionName)
        } catch (_: Throwable) {}
    }
}
