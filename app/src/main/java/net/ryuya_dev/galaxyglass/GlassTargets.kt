package net.ryuya_dev.galaxyglass

import android.os.Build

// Also used by the settings app, which runs without the libxposed hook API.
internal object GlassTargets {
    const val LAUNCHER = "com.sec.android.app.launcher"
    const val SYSTEM_UI = "com.android.systemui"
    const val CAPTURE = "com.samsung.android.app.smartcapture"
    const val CAPTURE_SETTING = "glass_capture_controls"
    private const val FINGERPRINT =
        "samsung/m3qjpnw/m3q:17/CP2A.260605.016/S948QOPU1BZI9_SJP1BZI9:user/release-keys"
    private const val BZJC_FINGERPRINT =
        "samsung/m3qjpnw/m3q:17/CP2A.260605.016/S948QOPU1BZJC_SJP1BZJC:user/release-keys"
    val HOSTS = setOf(LAUNCHER, SYSTEM_UI, CAPTURE)

    fun canCheckHomeGlass() = Build.VERSION.SDK_INT in 35..37 &&
        Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    fun canCheckSystemGlass() = Build.VERSION.SDK_INT == 37 && Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    fun supportsSystemGlass() = Build.VERSION.SDK_INT == 37 &&
        (Build.FINGERPRINT == FINGERPRINT || Build.FINGERPRINT == BZJC_FINGERPRINT)

    fun canCheckApplicationGlass() = Build.VERSION.SDK_INT >= 36

    fun supportsCaptureGlass() = Build.VERSION.SDK_INT in 36..37 &&
        Build.MANUFACTURER.equals("samsung", ignoreCase = true)
}
