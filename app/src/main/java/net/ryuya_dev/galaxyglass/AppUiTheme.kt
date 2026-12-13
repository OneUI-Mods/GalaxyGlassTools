package net.ryuya_dev.galaxyglass

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions

// 設定アプリ専用の配色。フック先とは共有しない。
object AppUiTheme {
    fun apply(application: Application) {
        val p = application.getSharedPreferences("app_ui", Application.MODE_PRIVATE)
        var mode = p.getInt("night", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        if (mode != AppCompatDelegate.MODE_NIGHT_NO && mode != AppCompatDelegate.MODE_NIGHT_YES)
            mode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        AppCompatDelegate.setDefaultNightMode(mode)
        val options = DynamicColorsOptions.Builder()
            .setPrecondition { _, _ -> isMaterialYouEnabled(application) }
            .build()
        DynamicColors.applyToActivitiesIfAvailable(application, options)
    }
}
