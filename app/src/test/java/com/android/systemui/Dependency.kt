package com.android.systemui

import com.samsung.systemui.splugins.SPluginManager

/** 初期化と監視開始の間にプラグインが読み込まれる状況を再現する。 */
internal class Dependency(private val manager: SPluginManager) {
    private fun getDependencyInner(type: Any) = manager.takeIf { type == SPluginManager::class.java }

    companion object {
        @JvmField var sDependency: Dependency? = null
    }
}
