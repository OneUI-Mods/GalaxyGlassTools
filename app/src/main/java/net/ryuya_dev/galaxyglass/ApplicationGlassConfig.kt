package net.ryuya_dev.galaxyglass

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import dev.ryuya.xposedkit.ProcessGuards

/** スコープ内のアプリとは外観設定だけを共有する。 */
internal data class ApplicationGlassConfig(val strength: Int, val tint: Int) {
    companion object {
        const val SYSTEM_SWITCH = "glass_system_apps"
        private const val LEGACY_INSTALLED_SWITCH = "glass_installed_apps"
        // 稼働中の 0.3.0 のシステムアプリが参照するグループ名を維持する。
        const val REMOTE = "system_app_appearance"

        fun read(prefs: SharedPreferences): ApplicationGlassConfig {
            val strength = if (prefs.getBoolean(SYSTEM_SWITCH, false)) {
                prefs.getInt(GlassAppearance.STRENGTH, GlassAppearance.DEFAULT_STRENGTH).coerceIn(0, 100)
            } else 0
            return ApplicationGlassConfig(strength, GlassAppearance.tintPercent(
                prefs.getInt(GlassAppearance.TINT, GlassAppearance.DEFAULT_TINT),
            ))
        }

        fun publish(local: SharedPreferences, remote: SharedPreferences): Boolean =
            remote.edit()
                .putBoolean(SYSTEM_SWITCH, local.getBoolean("enabled", true) && local.getBoolean(SYSTEM_SWITCH, true))
                // 0.4.0 が残っているサードパーティーのプロセスでも旧描画処理を無効にする。
                .putBoolean(LEGACY_INSTALLED_SWITCH, false)
                .putInt(GlassAppearance.STRENGTH, local.getInt(GlassAppearance.STRENGTH, GlassAppearance.DEFAULT_STRENGTH))
                .putInt(GlassAppearance.TINT, local.getInt(GlassAppearance.TINT, GlassAppearance.DEFAULT_TINT))
                .commit()
    }
}

internal object ApplicationGlassTargets {
    private const val SAMSUNG_KEYBOARD = "com.samsung.android.honeyboard"
    const val PACKAGE_INSTALLER = "com.google.android.packageinstaller"
    private const val UNINSTALL_LAUNCH = "com.android.packageinstaller.v2.ui.UninstallLaunch"
    private const val GOOGLE_PLAY_SERVICES = "com.google.android.gms"
    private val GMS_NON_UI_PROCESSES = setOf(
        "com.google.android.gms:unstable",
        "com.google.android.gms.persistent",
        "com.google.android.gms:snet",
    )

    /** 一括追加からは除外するが、Vector などで手動選択した場合は通常どおりガラス効果を適用する。 */
    private val AUTO_SCOPE_EXCLUDED_PACKAGES = setOf(
        "com.android.vending",
        GOOGLE_PLAY_SERVICES,
        "com.google.android.gsf",
        "com.google.android.apps.walletnfcrel",
    )

    fun allowsProcess(packageName: String, processName: String, isolated: Boolean = false): Boolean =
        ProcessGuards.isEligibleAppProcess(
            packageName = packageName,
            processName = processName,
            isFirstPackage = true,
            excludedProcesses = if (packageName == GOOGLE_PLAY_SERVICES) GMS_NON_UI_PROCESSES else emptySet(),
            isolated = isolated,
        )

    fun riskyScopedPackages(scoped: Collection<String>): List<String> =
        scoped.filter { it in AUTO_SCOPE_EXCLUDED_PACKAGES }.distinct().sorted()

    data class RiskyScopePromptState(val shouldPrompt: Boolean, val nextAcknowledged: Set<String>)

    /** スコープから外れたパッケージの確認を取り消し、再追加時に警告できるようにする。 */
    fun evaluateRiskyScopePrompt(
        currentRisky: Collection<String>,
        acknowledged: Set<String>,
    ): RiskyScopePromptState {
        val currentSet = currentRisky.filter { it in AUTO_SCOPE_EXCLUDED_PACKAGES }.toSet()
        val retained = acknowledged.intersect(currentSet)
        return RiskyScopePromptState(currentSet.any { it !in retained }, retained)
    }

    @Suppress("DEPRECATION")
    fun isUninstallConfirmation(packageName: String, activity: String, action: String?): Boolean =
        packageName == PACKAGE_INSTALLER && activity == UNINSTALL_LAUNCH &&
            (action == Intent.ACTION_DELETE || action == Intent.ACTION_UNINSTALL_PACKAGE)

    fun includes(app: ApplicationInfo): Boolean = includes(app.packageName, app.flags, app.enabled)

    fun includes(packageName: String, flags: Int, enabled: Boolean): Boolean =
        enabled && flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 &&
            flags and ApplicationInfo.FLAG_HAS_CODE != 0 &&
            packageName != "android" && packageName != BuildConfig.APPLICATION_ID && packageName !in GlassTargets.HOSTS

    /** ランチャーや明示リストから集めた候補を一括追加してよいか判定する。 */
    fun includesInAutoScope(app: ApplicationInfo): Boolean =
        includesInAutoScope(app.packageName, app.flags, app.enabled)

    fun includesInAutoScope(packageName: String, flags: Int, enabled: Boolean): Boolean =
        packageName !in AUTO_SCOPE_EXCLUDED_PACKAGES && includes(packageName, flags, enabled)

    /** 保持対象を除いた既存スコープについて、自動整理の要否を判定する。 */
    fun shouldPruneScopedPackage(app: ApplicationInfo): Boolean =
        shouldPruneScopedPackage(app.packageName, app.flags, app.enabled)

    fun shouldPruneScopedPackage(packageName: String, flags: Int, enabled: Boolean): Boolean =
        !enabled || includesInAutoScope(packageName, flags, enabled)

    fun hasUiActivity(name: String): Boolean = name != "android.app.AppDetailsActivity"

    /**
     * ランチャーアイコンを持たないが、ユーザーが実際に操作するシステムUI画面・ダイアログ・IMEの明示リスト。
     * 常駐バックグラウンドデーモン（GMS・電話・Bluetooth・Knox等）をスコープへ巻き込んで
     * 大量のVector DEXメモリを消費するのを防ぐため、対象を実UIアプリへ限定する。
     */
    internal val EXPLICIT_UI_PACKAGES: Set<String> = setOf(
        SAMSUNG_KEYBOARD,
        PACKAGE_INSTALLER,
        "com.android.packageinstaller",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.android.intentresolver",
        "com.google.android.intentresolver",
        "com.google.android.documentsui",
        "com.android.documentsui",
        "com.android.settings",
        "com.android.settings.intelligence",
        "com.samsung.android.incallui",
        "com.samsung.android.biometrics.app.setting",
        "com.samsung.android.samsungpass",
        "com.android.vpndialogs",
        "com.android.certinstaller",
        "com.android.printspooler",
        "com.google.android.captiveportallogin",
        "com.android.credentialmanager",
        "com.google.android.photopicker",
        "com.android.wallpaper.livepicker",
        "com.android.chrome",
        "com.samsung.android.dialer",
        "com.samsung.android.app.contacts",
        "com.sec.android.gallery3d",
        "com.sec.android.app.camera",
        "com.sec.android.app.myfiles",
    )

    /** ランチャーから起動できるアプリと明示リストから、一括追加するシステムアプリを返す。 */
    fun packages(pm: PackageManager): List<String> {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val launcherPackages =
            pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
                .mapNotNull { it.activityInfo?.packageName }
        val candidates = (launcherPackages + EXPLICIT_UI_PACKAGES).toSet()
        val appFlags = PackageManager.ApplicationInfoFlags.of(0L)
        return candidates
            .filter { pkg ->
                val info =
                    try {
                        pm.getApplicationInfo(pkg, appFlags)
                    } catch (_: PackageManager.NameNotFoundException) {
                        null
                    }
                info != null && includesInAutoScope(info)
            }
            .sorted()
    }

    /**
     * 旧バージョンの広範スコープで登録された常駐バックグラウンド系システムパッケージを特定し、
     * XposedService.removeScope で安全に除外できるよう一覧を返す。
     */
    fun obsoleteScopedPackages(
        scoped: Collection<String>,
        desired: Collection<String>,
        isObsoleteSystemCandidate: (String) -> Boolean,
    ): List<String> {
        // アプリ情報を取得できない場合も、手動選択した Google アプリは本人の操作でのみ外す。
        val keep = desired.toSet() + GlassTargets.HOSTS + AUTO_SCOPE_EXCLUDED_PACKAGES
        return scoped
            .asSequence()
            .filter { pkg -> pkg !in keep && isObsoleteSystemCandidate(pkg) }
            .distinct()
            .sorted()
            .toList()
    }

    fun hasInputMethodSurfaces(packageName: String): Boolean = inputMethodPlates(packageName).isNotEmpty()

    fun inputMethodPlates(packageName: String): Map<String, Int> =
        if (packageName == SAMSUNG_KEYBOARD) SAMSUNG_INPUT_PLATES else emptyMap()

    private val SAMSUNG_INPUT_PLATES = mapOf(
        "keyboard_background" to 18,
        "candidate_view" to 12,
        "clipboardPanel" to 20,
        "toolbar_background_layout" to 16,
        "toolbar_root_window" to 20,
    )

    val sheetPlates = mapOf("design_bottom_sheet" to 24)

    // 各アプリの BZI9 版 APK にあるリソース ID を使い、他のバージョンで見つからないものは飛ばす。
    fun plates(packageName: String): Map<String, Int> = when (packageName) {
        "com.android.settings" -> mapOf(
            "aa_settings_cardview" to 24, "sec_dynamic_app_bar_layout" to 0, "search_plate" to 22,
        )
        "com.samsung.android.dialer" -> mapOf(
            "toolbar_container" to 0, "integrated_search_container" to 22, "bottom_menu_container" to 24,
        )
        "com.samsung.android.app.contacts" -> mapOf(
            "share_contacts_app_bar" to 0, "search_container" to 22, "bottom_menu_container" to 24,
        )
        "com.sec.android.gallery3d" -> mapOf(
            "bottom_bar" to 24,
            "toolbar_container" to 0, "location_search_bar_layout" to 22,
        )
        "com.sec.android.app.camera" -> mapOf("capture_ai_bottom_action" to 24)
        "com.sec.android.app.myfiles" -> mapOf("myfiles_search_plate" to 22, "dialog_bottom_menu" to 24)
        "com.google.android.documentsui", "com.android.documentsui" -> mapOf("search_plate" to 22)
        "com.android.intentresolver", "com.google.android.intentresolver" -> mapOf(
            "chooser_dialog_content" to 24,
            "sem_chooser_select_apps_fragment_root_view" to 24,
            "sem_more_apps_grid_view" to 22,
        )
        "com.android.chrome" -> mapOf(
            "toolbar" to 0,
            "location_bar_background_view" to 22,
            "hub_toolbar" to 0,
        )
        else -> emptyMap()
    }

    fun layoutPlates(packageName: String): Map<String, Int> = when (packageName) {
        "com.android.intentresolver", "com.google.android.intentresolver" -> mapOf("resolver_profile_tab_button" to 20)
        else -> emptyMap()
    }

    fun usesOverlay(packageName: String, className: String): Boolean =
        packageName == "com.android.chrome" && className in CHROME_CANVAS_TOOLBARS

    private val CHROME_CANVAS_TOOLBARS = setOf(
        "org.chromium.chrome.browser.customtabs.features.toolbar.CustomTabToolbar",
        "org.chromium.chrome.browser.toolbar.top.ToolbarPhone",
        "org.chromium.chrome.browser.toolbar.top.ToolbarTablet",
        "org.chromium.chrome.browser.hub.HubToolbarView",
    )
}
