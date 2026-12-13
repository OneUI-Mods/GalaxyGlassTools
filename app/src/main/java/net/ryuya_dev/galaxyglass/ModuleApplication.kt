package net.ryuya_dev.galaxyglass

import android.app.Application

class ModuleApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppUiTheme.apply(this)
        FrameworkServiceConnection.register(this)
    }
}
