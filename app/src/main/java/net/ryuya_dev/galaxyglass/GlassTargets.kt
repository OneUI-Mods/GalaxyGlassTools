package net.ryuya_dev.galaxyglass

import android.os.Build

/**
 * Android 15（One UI 7）以降で、メーカー名に依存せずに各機能の検査を有効にする。
 * 実際の適用可否は、対象パッケージのクラス・メソッド・フィールドを照合して判定する。
 * 設定画面からも参照するため、libxposed API には依存しない。
 */
internal object GlassTargets {
    const val LAUNCHER = "com.sec.android.app.launcher"
    const val SYSTEM_UI = "com.android.systemui"
    const val CAPTURE = "com.samsung.android.app.smartcapture"
    const val CAPTURE_SETTING = "glass_capture_controls"
    val HOSTS = setOf(LAUNCHER, SYSTEM_UI, CAPTURE)

    /** One UI ホームのドックと長押しメニューを検査できるか判定する。 */
    fun canCheckHomeGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 35

    /** SystemUI のガラス効果に必要な条件を検査できるか判定する。 */
    fun canCheckSystemGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 35

    /** SystemUI の起動判定には、検査対象と同じ SDK 条件を使う。 */
    fun supportsSystemGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = canCheckSystemGlass(sdk)

    /** フォルダや各種メニューを含むホーム全体と Edge パネル設定を検査できるか判定する。 */
    fun supportsFullHomeGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 35

    enum class HostStartMode { DOCK_ONLY, REVIEWED_PREPARED, DISCOVERED_OR_DOCK }

    fun resolveHostStartMode(target: String, sdk: Int = Build.VERSION.SDK_INT): HostStartMode =
        when {
            target == LAUNCHER && !supportsFullHomeGlass(sdk) -> HostStartMode.DOCK_ONLY
            supportsSystemGlass(sdk) -> HostStartMode.REVIEWED_PREPARED
            else -> HostStartMode.DISCOVERED_OR_DOCK
        }

    /** ほかのアプリの検査とシステムアプリの一括スコープ追加を有効にするか判定する。 */
    fun canCheckApplicationGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 35

    /** Samsung Capture のガラス効果に必要な条件を検査できるか判定する。 */
    fun supportsCaptureGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 35
}
