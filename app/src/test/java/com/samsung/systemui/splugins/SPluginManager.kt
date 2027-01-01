package com.samsung.systemui.splugins

import android.content.ComponentName
import android.content.Context

internal interface SPluginManager

/** 実機と同じクラス名と引数で、生成時のフックと読み込み済み一覧の探索を検証する。 */
@Suppress("UNUSED_PARAMETER")
internal class SPluginInstanceManager(plugins: Collection<*>) {
    private val mPluginHandler = PluginHandler(plugins)

    class PluginHandler(private val mPlugins: Collection<*>) {
        fun handleLoadPlugin(component: ComponentName) = Unit
    }

    class PluginContextWrapper(context: Context, loader: ClassLoader)

    class PluginInfo(
        private val mPackage: String,
        private val mPluginContext: Context?,
        private val mPlugin: Any? = null,
    )
}
