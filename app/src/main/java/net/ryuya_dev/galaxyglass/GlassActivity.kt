package net.ryuya_dev.galaxyglass

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import net.ryuya_dev.galaxyglass.FrameworkServiceConnection.ScopeResult
import net.ryuya_dev.galaxyglass.FrameworkServiceConnection.ScopeState

/** SystemUI は円形タイルと音量アイコンの視認性を改善した世代から有効にする。 */
internal fun hostVersionMatches(key: String, version: Int): Boolean {
    val minimum = when {
        key.startsWith(GlassTargets.SYSTEM_UI + ".") -> 109
        key.startsWith(GlassTargets.CAPTURE + ".") -> 24
        else -> BuildConfig.VERSION_CODE
    }
    return version in minimum..BuildConfig.VERSION_CODE
}

class GlassActivity : AppCompatActivity() {
    private enum class Page(@StringRes val title: Int, @IdRes val view: Int) {
        APPEARANCE(R.string.glass_settings_tab_appearance, R.id.glass_appearance_page),
        TARGETS(R.string.glass_settings_tab_targets, R.id.glass_targets_page),
        MANAGEMENT(R.string.glass_settings_tab_management, R.id.glass_management_page),
    }

    private enum class TargetOption(
        val host: String, val key: String, @IdRes val control: Int, @IdRes val status: Int,
    ) {
        QUICK(GlassTargets.SYSTEM_UI, GlassAppearance.QUICK, R.id.glass_quick, R.id.glass_quick_state),
        NOTIFICATIONS(GlassTargets.SYSTEM_UI, GlassAppearance.NOTIFICATIONS,
            R.id.glass_notifications, R.id.glass_notifications_state),
        LOCK_SCREEN(GlassTargets.SYSTEM_UI, GlassAppearance.LOCK_SCREEN, R.id.glass_lock_screen, R.id.glass_lock_screen_state),
        VOLUME(GlassTargets.SYSTEM_UI, GlassAppearance.VOLUME, R.id.glass_volume, R.id.glass_volume_state),
        MENUS(GlassTargets.SYSTEM_UI, GlassAppearance.SYSTEM_SURFACES,
            R.id.glass_system_surfaces, R.id.glass_system_surfaces_state),
        HOME(GlassTargets.LAUNCHER, GlassAppearance.HOME, R.id.glass_home, R.id.glass_home_state),
        CAPTURE(GlassTargets.CAPTURE, GlassTargets.CAPTURE_SETTING, R.id.glass_capture, R.id.glass_capture_state);

        val statusKey: String get() = "$host.$key"
    }

    private val prefs by lazy { getSharedPreferences(ConfigProvider.PREFS, Context.MODE_PRIVATE) }
    private lateinit var statePrefs: SharedPreferences
    private var stateListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var refreshTargetStates: (() -> Unit)? = null
    private var scopeStatus: TextView? = null
    private var scopeGeneration = 0
    private val connectionListener = { updateSystemAppScope(request = false) }
    private var riskyScopeDialog: AlertDialog? = null
    private var riskyScopePackages = emptyList<String>()
    private var deferRiskyScopePrompt = false
    private var removingRiskyScopes = false
    private var page = Page.APPEARANCE

    override fun onResume() {
        super.onResume()
        refreshTargetStates?.invoke()
        deferRiskyScopePrompt = false
        updateSystemAppScope(request = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_PAGE, page.ordinal)
    }

    override fun onDestroy() {
        FrameworkServiceConnection.removeConnectionListener(connectionListener)
        riskyScopeDialog?.dismiss()
        riskyScopeDialog = null
        stateListener?.let(statePrefs::unregisterOnSharedPreferenceChangeListener)
        super.onDestroy()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            val lightSurface = !resources.configuration.isNightModeActive
            isAppearanceLightStatusBars = lightSurface
            isAppearanceLightNavigationBars = lightSurface
        }
        setContentView(R.layout.activity_glass)
        val root = requireViewById<View>(R.id.glass_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(root)

        GlassSettings.migrate(this)
        statePrefs = getSharedPreferences("host_status", Context.MODE_PRIVATE)
        val supported = GlassTargets.canCheckHomeGlass() || GlassTargets.supportsCaptureGlass() ||
            GlassTargets.canCheckSystemGlass()
        bindAppearanceAndTargets(supported)
        bindManagement(supported)
        bindPages(Page.entries.getOrElse(state?.getInt(STATE_PAGE) ?: 0) { Page.APPEARANCE })
        if (GlassTargets.canCheckApplicationGlass()) {
            FrameworkServiceConnection.addConnectionListener(connectionListener)
            updateSystemAppScope(request = false)
        }
    }

    private fun bindPages(initialPage: Page) {
        val tabs = requireViewById<TabLayout>(R.id.glass_tabs)
        val pages = Page.entries.associateWith { requireViewById<View>(it.view) }
        for (pageView in pages.values) capSettingsWidth(pageView)
        for (item in Page.entries) {
            tabs.addTab(tabs.newTab().setText(item.title), false)
        }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                page = Page.entries[tab.position]
                for ((item, view) in pages) {
                    view.visibility = if (item == page) View.VISIBLE else View.GONE
                }
                if (page == Page.TARGETS) updateSystemAppScope(request = false)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        tabs.getTabAt(initialPage.ordinal)?.select()
    }

    private fun capSettingsWidth(pageView: View) {
        val body = (pageView as? android.view.ViewGroup)?.getChildAt(0) as? android.widget.LinearLayout ?: return
        val maximum = (704 * resources.displayMetrics.density).toInt()
        body.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val available = right - left - body.paddingLeft - body.paddingRight
            for (index in 0 until body.childCount) {
                val row = body.getChildAt(index)
                if (row.id == R.id.glass_preview) continue
                val params = row.layoutParams as android.widget.LinearLayout.LayoutParams
                val width = if (available > maximum) maximum else android.view.ViewGroup.LayoutParams.MATCH_PARENT
                if (params.width != width) {
                    params.width = width
                    params.gravity = android.view.Gravity.CENTER_HORIZONTAL
                    row.layoutParams = params
                }
            }
        }
    }

    private fun bindAppearanceAndTargets(supported: Boolean) {
        val master = requireViewById<MaterialSwitch>(R.id.glass_enabled).apply {
            isChecked = prefs.getBoolean("enabled", true)
        }
        val switches = TargetOption.entries.associateWith { target ->
            requireViewById<MaterialSwitch>(target.control).apply {
                isChecked = if (target == TargetOption.LOCK_SCREEN) GlassAppearance.lockScreenEnabled(prefs)
                    else prefs.getBoolean(target.key, false)
                isEnabled = !supported || when (target) {
                    TargetOption.CAPTURE -> GlassTargets.supportsCaptureGlass()
                    TargetOption.HOME -> GlassTargets.canCheckHomeGlass()
                    else -> GlassTargets.canCheckSystemGlass()
                }
            }
        }
        val systemApps = requireViewById<MaterialSwitch>(R.id.glass_system_apps)
        systemApps.isChecked = prefs.getBoolean(ApplicationGlassConfig.SYSTEM_SWITCH, true)
        scopeStatus = requireViewById(R.id.glass_system_app_scope_status)
        systemApps.isEnabled = GlassTargets.canCheckApplicationGlass()
        requireViewById<View>(R.id.glass_system_app_scope).apply {
            isEnabled = systemApps.isEnabled
            setOnClickListener { updateSystemAppScope(request = true) }
        }
        requireViewById<MaterialButton>(R.id.glass_risky_scope_remove).setOnClickListener {
            removeRiskyScopes(riskyScopePackages)
        }
        requireViewById<TextView>(R.id.glass_preview_notice).apply {
            visibility = if (supported) View.GONE else View.VISIBLE
            setText(R.string.glass_settings_preview_only)
        }

        val preview = requireViewById<GlassPreview>(R.id.glass_preview)
        val strength = requireViewById<Slider>(R.id.glass_strength)
        val strengthLabel = requireViewById<TextView>(R.id.glass_value)
        val tint = requireViewById<Slider>(R.id.glass_tint)
        val tintLabel = requireViewById<TextView>(R.id.glass_tint_value)
        val savedStrength = prefs.getInt(GlassAppearance.STRENGTH, GlassAppearance.DEFAULT_STRENGTH).coerceIn(0, 100)
        if (savedStrength % 5 != 0) strength.stepSize = 1f
        strength.value = savedStrength.toFloat()
        tint.value = GlassAppearance.tintPercent(
            prefs.getInt(GlassAppearance.TINT, GlassAppearance.DEFAULT_TINT),
        ).toFloat()

        val targetNotice = requireViewById<TextView>(R.id.glass_targets_notice)
        val statuses = TargetOption.entries.associateWith { requireViewById<TextView>(it.status) }
        fun displayStatus() {
            targetNotice.visibility = if (!master.isChecked) View.VISIBLE else View.GONE
            targetNotice.setText(R.string.glass_settings_master_off_notice)
            if (!supported) return
            val currentBoot = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
            for ((target, control) in switches) {
                val status = statuses.getValue(target)
                if (!master.isChecked || !control.isChecked || !control.isEnabled || strength.value <= 0f) {
                    status.visibility = View.GONE
                    continue
                }
                status.setText(targetState(target.statusKey, currentBoot))
                status.visibility = View.VISIBLE
            }
        }
        refreshTargetStates = ::displayStatus
        if (supported) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> displayStatus() }
            stateListener = listener
            statePrefs.registerOnSharedPreferenceChangeListener(listener)
        }

        fun updatePreview() {
            val showGlass = master.isChecked
            preview.appearance = GlassAppearance(
                quick = showGlass,
                notifications = showGlass,
                home = showGlass,
                strength = strength.value.toInt(),
                tint = tint.value.toInt(),
                volume = showGlass,
                volumeTheme = prefs.getInt("volume", 0),
                systemSurfaces = showGlass,
            )
            strengthLabel.text = getString(R.string.qs_percent, strength.value.toInt())
            tintLabel.text = getString(R.string.qs_percent, tint.value.toInt())
            displayStatus()
        }

        fun publishAppearance() {
            if (supported) contentResolver.notifyChange(ConfigProvider.URI, null)
            if (GlassTargets.canCheckApplicationGlass()) {
                FrameworkServiceConnection.publishApplicationGlassConfig(this)
            }
        }

        master.setOnCheckedChangeListener { _, enabled ->
            prefs.edit().putBoolean("enabled", enabled).apply()
            updatePreview()
            publishAppearance()
        }
        for ((target, switch) in switches) {
            switch.setOnCheckedChangeListener { _, enabled ->
                if (supported) prefs.edit().putBoolean(target.key, enabled).apply()
                displayStatus()
                publishAppearance()
            }
        }
        systemApps.setOnCheckedChangeListener { _, enabled ->
            prefs.edit().putBoolean(ApplicationGlassConfig.SYSTEM_SWITCH, enabled).apply()
            FrameworkServiceConnection.publishApplicationGlassConfig(this)
        }

        fun bindSlider(control: Slider, key: String) {
            val publish = Runnable { publishAppearance() }
            control.addOnChangeListener { _, position, fromUser ->
                if (fromUser) {
                    prefs.edit().putInt(key, position.toInt()).apply()
                    control.removeCallbacks(publish)
                    control.postDelayed(publish, 80L)
                }
                updatePreview()
            }
        }
        bindSlider(strength, GlassAppearance.STRENGTH)
        bindSlider(tint, GlassAppearance.TINT)
        updatePreview()
    }

    @StringRes
    private fun targetState(key: String, boot: Int): Int {
        if (!matchesCurrentHost(key, boot)) return R.string.glass_state_reload
        return when (statePrefs.getString("$key.state", "")) {
            "DRAWN" -> R.string.glass_state_drawn
            "UNSUPPORTED", "CRASH_GUARD" -> R.string.glass_state_error
            else -> R.string.glass_state_pending
        }
    }

    private fun matchesCurrentHost(key: String, boot: Int): Boolean {
        val version = statePrefs.getInt("$key.version", 0)
        return hostVersionMatches(key, version) && statePrefs.getInt("$key.boot", -2) == boot
    }

    private fun bindManagement(supported: Boolean) {
        bindMaterialYou(window.decorView)
        requireViewById<TextView>(R.id.glass_requirements).setText(
            when {
                !supported -> R.string.glass_preview_only
                GlassSettings.pending(this) -> R.string.glass_migration_pending
                !GlassTargets.canCheckApplicationGlass() -> R.string.glass_requirements_home_only
                else -> R.string.glass_requirements
            },
        )
        if (supported) requireViewById<View>(R.id.glass_surface_diagnostics).apply {
            visibility = View.VISIBLE
            setOnClickListener { showSurfaceDiagnostics() }
        }
        requireViewById<View>(R.id.glass_crash_guard_reset).setOnClickListener {
            confirmResetCrashGuard()
        }
        requireViewById<View>(R.id.glass_licenses).setOnClickListener {
            startActivity(Intent(this, LicensesActivity::class.java))
        }
        bindReloadButtons()
    }

    /** クラッシュ保護の解除確認ダイアログを表示し、承認時に全ホスト向け解除エポックを更新する。 */
    private fun confirmResetCrashGuard() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.glass_crash_guard_reset)
            .setMessage(R.string.glass_crash_guard_reset_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.glass_crash_guard_reset_action) { _, _ ->
                ConfigProvider.resetCrashGuard(this) { saved ->
                    if (isDestroyed || isFinishing) return@resetCrashGuard
                    if (!saved) {
                        Toast.makeText(this, R.string.glass_crash_guard_reset_failed, Toast.LENGTH_LONG).show()
                        return@resetCrashGuard
                    }
                    refreshTargetStates?.invoke()
                    Snackbar.make(
                        requireViewById(R.id.glass_root),
                        R.string.glass_crash_guard_reset_done,
                        Snackbar.LENGTH_LONG,
                    ).show()
                }
            }
            .show()
    }

    private fun updateSystemAppScope(request: Boolean) {
        if (!GlassTargets.canCheckApplicationGlass()) return
        val status = scopeStatus ?: return
        val generation = ++scopeGeneration
        // 画面の生成・再開・接続通知が続いたときは、照会を一回にまとめる。
        status.post {
            if (isDestroyed || isFinishing || (!request && generation != scopeGeneration)) return@post
            FrameworkServiceConnection.applicationScope(this, request) { result ->
                runOnUiThread {
                    if (!request && generation != scopeGeneration) return@runOnUiThread
                    displaySystemAppScope(result)
                }
            }
        }
    }

    private fun displaySystemAppScope(result: ScopeResult, fromRemoval: Boolean = false) {
        val packages = result.riskyPackages
        // 除外直後に画面を閉じても、次の追加時には改めて確認する。
        val shouldPrompt = result.scopeAvailable && reconcileRiskyScopeAcknowledgments(packages)
        if (isDestroyed || isFinishing) return
        scopeStatus?.text = when (result.state) {
            ScopeState.COUNT -> getString(R.string.glass_system_app_scope_count, result.applied, result.total)
            ScopeState.APPROVED -> getString(R.string.glass_system_app_scope_approved, result.applied, result.total)
            ScopeState.REQUESTED -> getString(R.string.glass_system_app_scope_pending)
            ScopeState.DISCONNECTED -> getString(R.string.glass_system_app_scope_disconnected)
            ScopeState.FAILED -> getString(
                if (fromRemoval) R.string.glass_risky_scope_remove_failed else R.string.glass_system_app_scope_failed,
            )
        }
        if (!result.scopeAvailable && result.state == ScopeState.FAILED) return
        if (riskyScopePackages != packages) {
            riskyScopeDialog?.dismiss()
            deferRiskyScopePrompt = false
            riskyScopePackages = packages
        }
        requireViewById<View>(R.id.glass_risky_scope_card).visibility =
            if (packages.isEmpty()) View.GONE else View.VISIBLE
        if (packages.isEmpty()) return

        val message = getString(R.string.glass_risky_scope_warning_body, riskyScopeAppList(packages))
        requireViewById<TextView>(R.id.glass_risky_scope_message).text = message
        if (!shouldPrompt) {
            riskyScopeDialog?.dismiss()
            return
        }
        if (fromRemoval && result.state == ScopeState.FAILED) deferRiskyScopePrompt = true
        if (removingRiskyScopes || deferRiskyScopePrompt || riskyScopeDialog?.isShowing == true ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return

        showRiskyScopeDialog(packages, message)
    }

    private fun reconcileRiskyScopeAcknowledgments(packages: List<String>): Boolean {
        val acknowledged = prefs.getStringSet(ACKNOWLEDGED_RISKY_PACKAGES, emptySet()).orEmpty()
        val prompt = ApplicationGlassTargets.evaluateRiskyScopePrompt(packages, acknowledged)
        if (prompt.nextAcknowledged != acknowledged) {
            prefs.edit().putStringSet(ACKNOWLEDGED_RISKY_PACKAGES, prompt.nextAcknowledged).apply()
        }
        return prompt.shouldPrompt
    }

    private fun showRiskyScopeDialog(packages: List<String>, message: String) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.glass_risky_scope_warning_title)
            .setMessage(message)
            .setPositiveButton(R.string.glass_risky_scope_remove_action) { _, _ -> removeRiskyScopes(packages) }
            .setNegativeButton(R.string.glass_risky_scope_keep_action) { _, _ ->
                prefs.edit().putStringSet(ACKNOWLEDGED_RISKY_PACKAGES, packages.toSet()).apply()
            }
            .setOnCancelListener { deferRiskyScopePrompt = true }
            .create()
        dialog.setOnDismissListener {
            if (riskyScopeDialog === dialog) riskyScopeDialog = null
        }
        riskyScopeDialog = dialog
        dialog.show()
    }

    private fun riskyScopeAppList(packages: List<String>): String = packages.joinToString("\n") { name ->
        val label = runCatching {
            val info = packageManager.getApplicationInfo(name, PackageManager.ApplicationInfoFlags.of(0))
            packageManager.getApplicationLabel(info).toString().trim()
        }.getOrNull()
        if (label.isNullOrEmpty() || label == name) "• $name" else "• $label ($name)"
    }

    private fun removeRiskyScopes(packages: List<String>) {
        if (removingRiskyScopes || packages.isEmpty()) return
        removingRiskyScopes = true
        val button = requireViewById<MaterialButton>(R.id.glass_risky_scope_remove)
        button.isEnabled = false
        riskyScopeDialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
        FrameworkServiceConnection.removeRiskyScopes(this, packages) { result ->
            runOnUiThread {
                removingRiskyScopes = false
                displaySystemAppScope(result, fromRemoval = true)
                if (isDestroyed || isFinishing) return@runOnUiThread
                button.isEnabled = true
                val removed = result.state == ScopeState.COUNT
                val message = if (removed) R.string.glass_risky_scope_removed else R.string.glass_risky_scope_remove_failed
                Snackbar.make(requireViewById(R.id.glass_root), message, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private fun bindReloadButtons() {
        val buttons = TargetReload.Target.entries.associateWith { requireViewById<MaterialButton>(it.button) }
        val available = buttons.keys.associateWith { target ->
            if (target == TargetReload.Target.CAPTURE && !GlassTargets.supportsCaptureGlass()) {
                return@associateWith false
            }
            try {
                val app = packageManager.getApplicationInfo(target.packageName, PackageManager.ApplicationInfoFlags.of(0))
                app.enabled
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
        for ((target, button) in buttons) {
            button.isEnabled = available.getValue(target)
            button.setOnClickListener {
                val status = requireViewById<TextView>(R.id.glass_reload_status)
                if (TargetReload.start(target) { result ->
                        runOnUiThread {
                            if (isDestroyed) return@runOnUiThread
                            status.setText(result.message)
                            for ((item, action) in buttons) action.isEnabled = available.getValue(item)
                        }
                    }) {
                    buttons.values.forEach { it.isEnabled = false }
                    status.setText(R.string.glass_reload_working)
                }
            }
        }
    }

    private fun showSurfaceDiagnostics() {
        val boot = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        val snapshot = statePrefs.all
        val rows = snapshot.keys.asSequence()
            .filter { it.endsWith(".state") }
            .mapNotNull { key ->
                val base = key.removeSuffix(".state")
                val prefix = when {
                    base.startsWith(GlassSurfaceStage.SYSTEM_STATUS_PREFIX) -> GlassSurfaceStage.SYSTEM_STATUS_PREFIX
                    base.startsWith(GlassSurfaceStage.HOME_STATUS_PREFIX) -> GlassSurfaceStage.HOME_STATUS_PREFIX
                    else -> return@mapNotNull null
                }
                if (snapshot["$base.boot"] != boot ||
                    !hostVersionMatches(base, snapshot["$base.version"] as? Int ?: 0)) return@mapNotNull null
                val stage = GlassSurfaceStage.entries.firstOrNull { it.name == snapshot[key] } ?: return@mapNotNull null
                val name = base.removePrefix(prefix)
                val label = when (name) {
                    GlassSystemCatalog.EDITOR -> getString(R.string.glass_surface_editor)
                    GlassSystemCatalog.LOCK_NOTIFICATIONS -> getString(R.string.glass_surface_lock_notifications)
                    "notification_guts" -> getString(R.string.glass_surface_notification_controls)
                    "notification_2025_conversation_info" -> getString(R.string.glass_surface_conversation)
                    "notification_2025_partial_conversation_info" -> getString(R.string.glass_surface_partial_conversation)
                    "ongoing_nowbar_view", GlassSystemCatalog.NOW_BAR_CARD -> getString(R.string.glass_surface_now_bar)
                    "charger_nowbar_view" -> getString(R.string.glass_surface_now_bar_charging)
                    else -> name.replace('_', ' ')
                }
                getString(R.string.glass_status_line, label, getString(stage.label))
            }.sorted().toList()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.glass_surface_diagnostics)
            .setPositiveButton(android.R.string.ok, null)
        if (rows.isEmpty()) {
            dialog.setMessage(R.string.glass_surface_diagnostics_empty)
        } else {
            val density = resources.displayMetrics.density
            val inset = (24 * density).toInt()
            val content = com.google.android.material.textview.MaterialTextView(this).apply {
                text = rows.joinToString("\n\n")
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setTextIsSelectable(true)
                setLineSpacing(4 * density, 1f)
                setPaddingRelative(inset, inset / 2, inset, inset / 2)
            }
            dialog.setView(android.widget.ScrollView(this).apply { addView(content) })
        }
        dialog.show()
    }

    private companion object {
        const val STATE_PAGE = "settings_page"
        const val ACKNOWLEDGED_RISKY_PACKAGES = "acknowledged_risky_scope_packages"
    }
}
