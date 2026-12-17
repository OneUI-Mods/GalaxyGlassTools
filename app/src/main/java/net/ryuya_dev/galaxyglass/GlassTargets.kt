package net.ryuya_dev.galaxyglass

import android.os.Build

/**
 * 対象ホストパッケージおよびプラットフォーム条件の定義。
 * 設定画面からも参照されるため libxposed API には依存せず、メーカー名縛りも行わない。
 * 実際の動作可否は対象パッケージ・クラス・メソッド契約の一致によって検証する。
 */
internal object GlassTargets {
    const val LAUNCHER = "com.sec.android.app.launcher"
    const val SYSTEM_UI = "com.android.systemui"
    const val CAPTURE = "com.samsung.android.app.smartcapture"
    const val CAPTURE_SETTING = "glass_capture_controls"
    val HOSTS = setOf(LAUNCHER, SYSTEM_UI, CAPTURE)

    /** ホーム向けグラス契約の検査対象 SDK かを判定する（メーカー名縛りなし）。 */
    fun canCheckHomeGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 35

    /** SystemUI 向けグラス契約の検査対象 SDK かを判定する（メーカー名縛りなし）。 */
    fun canCheckSystemGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 36

    /** ビルド番号・メーカー名縛りを廃止し、対象 SDK と DexKit／クラス契約検証で判定する。 */
    fun supportsSystemGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = canCheckSystemGlass(sdk)

    /** ドックと長押しメニュー以外のホーム機能と Edge 設定は One UI 8（Android 16）以降で検査する。 */
    fun supportsFullHomeGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 36

    enum class HostStartMode { DOCK_ONLY, REVIEWED_PREPARED, DISCOVERED_OR_DOCK }

    fun resolveHostStartMode(target: String, sdk: Int = Build.VERSION.SDK_INT): HostStartMode =
        when {
            target == LAUNCHER && !supportsFullHomeGlass(sdk) -> HostStartMode.DOCK_ONLY
            supportsSystemGlass(sdk) -> HostStartMode.REVIEWED_PREPARED
            else -> HostStartMode.DISCOVERED_OR_DOCK
        }

    /** 一般アプリ向けグラス契約の検査対象 SDK かを判定する。 */
    fun canCheckApplicationGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 36

    /** キャプチャ画面向けグラス契約の検査対象 SDK かを判定する（メーカー名縛りなし）。 */
    fun supportsCaptureGlass(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 36
}
