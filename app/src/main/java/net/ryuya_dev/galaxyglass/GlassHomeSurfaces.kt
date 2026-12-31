package net.ryuya_dev.galaxyglass

import android.content.Context
import android.os.Handler
import android.view.View
import android.view.ViewGroup
import androidx.annotation.RequiresApi
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.util.concurrent.Executor

/** ドックとポップアップフォルダの背景に、コンテンツの下から光沢を加える。 */
@RequiresApi(33)
internal class GlassHomeSurfaces(
    context: Context,
    loader: ClassLoader,
    main: Handler,
    worker: Executor,
    private val level: () -> Int,
    dark: () -> Boolean,
    private val material: GlassMaterial,
    private val onDrawn: () -> Unit,
    onSurface: (String, GlassSurfaceStage) -> Unit,
    dockContract: GlassDockContract? = null,
) {
    private val setup = dockContract?.setup ?: run {
        val container = DexSymbols.findClass(
            "com.honeyspace.ui.honeypots.hotseat.presentation.HotseatContainer", false, loader,
        ).asSubclass(ViewGroup::class.java)
        val model = DexSymbols.findClass(
            "com.honeyspace.ui.honeypots.hotseat.viewmodel.HotseatViewModel", false, loader,
        )
        container.getDeclaredMethod("setup", model)
    }
    private val container = setup.declaringClass.asSubclass(ViewGroup::class.java)
    private val dock = CompactGlassDock(context, loader, main, worker, level, dark, material, onDrawn, dockContract)
    private val folderIcons = if (dockContract == null) {
        runCatching { GlassFolderIcons(loader, level, dark, material, onDrawn) }.onFailure {
            HookEntry.log("GLASS_FOLDER_ICONS_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    } else null
    private val folderBackdrop = if (dockContract == null) {
        runCatching { GlassFolderBackdrop(loader, level, dark, material, onDrawn) }.onFailure {
            HookEntry.log("GLASS_FOLDER_LENS_UNAVAILABLE ${it.javaClass.simpleName}")
        }.getOrNull()
    } else null
    private val controls =
        GlassLauncherControls(context, loader, level, dark, material, onDrawn, onSurface,
            quickOptionsOnly = dockContract != null)

    init {
        ModernHook.aroundMethod(setup) { chain ->
            val result = chain.proceed()
            val view = chain.thisObject as ViewGroup
            safely { dock.watch(view) }
            result
        }
    }

    fun find(root: View) = safely { scan(root) }

    private fun scan(root: View) {
        if (isHomeWidgetBoundary(root)) return
        if (root.javaClass == container) dock.watch(root as ViewGroup)
        folderBackdrop?.find(root)
        controls.find(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) scan(root.getChildAt(index))
    }

    fun idleForHotReload() = folderIcons?.idleForHotReload() != false &&
        folderBackdrop?.idleForHotReload() != false

    fun stateForReload() = controls.stateForReload()

    fun reconnect(saved: Any?) = controls.reconnect(saved)

    fun close() {
        for (retire in listOf<() -> Unit>(dock::close, { folderIcons?.close() }, { folderBackdrop?.close() }, controls::close)) {
            runCatching(retire).onFailure { HookEntry.log("GLASS_HOME_RETIRE ${it.javaClass.simpleName}") }
        }
    }

    fun refresh() {
        safely { dock.refresh() }
        safely { folderIcons?.refresh() }
        safely { folderBackdrop?.refresh() }
        safely { controls.refresh() }
    }

    fun wallpaperChanged() = dock.wallpaperChanged()

    fun clearDockBackdrops() = dock.clearBackdrops()

    fun stopDockTransition() = dock.stopTransition()

    fun followDockTransition() = dock.followTransition()

    private fun safely(action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            HookEntry.log("GLASS_HOME " + error.javaClass.simpleName)
        }
    }

}

/** ワークスペース上でセルを占有するビューには透明部分も含まれる。 */
internal fun isHomeWidgetBoundary(view: View): Boolean = view is android.appwidget.AppWidgetHostView ||
    view.javaClass.name == "com.honeyspace.ui.common.widget.WidgetHostViewContainer" ||
    view.javaClass.name == "com.honeyspace.ui.honeypots.stackedwidget.presentation.StackedWidgetContainer"
