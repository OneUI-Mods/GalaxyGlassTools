package net.ryuya_dev.galaxyglass

import android.app.Application
import android.app.Dialog
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.ListPopupWindow
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.collection.SparseArrayCompat
import androidx.core.view.OneShotPreDrawListener
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

internal fun needsSurfaceRefresh(visible: Boolean, legacyOwnsBackground: Boolean, hasEffect: Boolean): Boolean =
    (visible && !legacyOwnsBackground) != hasEffect

internal fun isQuickBarLayout(name: String): Boolean = when (name) {
    "qs_panel_multi_sim_preffered_slot", "qs_quick_control_bar",
    GlassSystemCatalog.MEDIA_BUTTONS, GlassSystemCatalog.BRIGHTNESS, "sec_media_view" -> true
    else -> false
}

internal fun shadePill(layout: String, inShade: Boolean, floating: Boolean, hasPanel: Boolean): QuickPill? = when {
    !inShade || floating || hasPanel -> null
    layout == GlassSystemCatalog.BRIGHTNESS -> QuickPill.BRIGHTNESS
    layout == GlassSystemCatalog.MEDIA_BUTTONS -> QuickPill.BUTTON
    else -> null
}

/** レイアウト生成時に対象の SystemUI プレートにガラス効果を追加する。 */
@RequiresApi(33)
internal class GlassSystemSurfaces(
    private val app: Application,
    loader: ClassLoader,
    private val main: Handler,
    private val strength: () -> Int,
    private val quickStrength: () -> Int,
    private val lockStrength: () -> Int,
    private val lockScreenVisible: () -> Boolean,
    private val unlocked: () -> Boolean,
    private val refreshUnlock: () -> Unit,
    private val screenOn: () -> Boolean,
    private val material: GlassMaterial,
    private val panelBackdrop: () -> GlassPanelBackdrop?,
    private val canUseShadeBackdrop: Boolean,
    private val onTransparencyChanged: () -> Unit,
    private val onDrawn: () -> Unit,
    private val onQuickDrawn: () -> Unit,
    private val onLockDrawn: () -> Unit,
    private val onSurface: (String, GlassSurfaceStage) -> Unit,
) {
    private val catalog = GlassSystemCatalog.resolve(app.resources).let { resolved ->
        SparseArrayCompat<GlassSystemCatalog.Surface>(resolved.size).apply {
            for ((id, surface) in resolved) put(id, surface)
        }
    }
    private val nowBarCards = GlassNowBarCards()
    private val hooks = mutableListOf<ModernHook.Handle>()
    private val scopes = WeakHashMap<View, Scope>()
    private val owners = WeakHashMap<View, Scope>()
    private val windows = WeakHashMap<View, WeakReference<Window>>()
    private val loggedSurfaces = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val loggedRefractions = mutableSetOf<String>()
    private val refracting = WeakHashMap<View, Refraction>()
    private var refractingPills = 0
    private var refractingMedia = 0
    private val notificationPlates = WeakHashMap<View, Unit>()
    private val nowBarRootId = viewId("now_bar_rootview", GlassTargets.SYSTEM_UI)
    private val artworkId = viewId("sec_album_art")
    private val sliderId = viewId("slider")
    private val parentPanelId = viewId("parentPanel", "android")
    private val samsungParentPanelId = viewId("parentPanel")
    @Volatile private var reduceTransparency = reducedTransparency()
    private var tips: GlassSamsungTips? = null
    private var transparency: ContentObserver? = null
    @Volatile private var retired = false
    private val pipControls = if (canUseShadeBackdrop) runCatching { GlassPipControls() }
        .onFailure { HookEntry.log("GLASS_PIP_FEEDBACK_UNAVAILABLE ${it.javaClass.simpleName}") }.getOrNull()
        else null
    private val pipSeekInput = if (canUseShadeBackdrop) GlassPipSeekInput(loader) else null
    private val hiddenPipMenu = if (canUseShadeBackdrop) runCatching { HiddenPipMenuSurface(loader) }
        .onFailure { HookEntry.log("GLASS_PIP_EMPTY_MENU_UNAVAILABLE ${it.javaClass.simpleName}") }
        .getOrNull() else null

    init {
        try {
            install()
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    private fun viewId(name: String, packageName: String = app.packageName) =
        app.resources.getIdentifier(name, "id", packageName)

    private fun install() {
        check(catalog.size() != 0 || nowBarRootId != 0) { "No SystemUI glass anchors resolved" }
        val inflate = LayoutInflater::class.java.getMethod(
            "inflate", Int::class.javaPrimitiveType, ViewGroup::class.java, Boolean::class.javaPrimitiveType,
        )
        val show = Dialog::class.java.getMethod("show")
        hooks += ModernHook.aroundMethod(inflate) { chain ->
            val spec = catalog[chain.getArg(0) as Int]
            if (retired || (spec == null && nowBarRootId == 0)) return@aroundMethod chain.proceed()
            val parent = chain.getArg(1) as? ViewGroup
            val before = parent?.childCount ?: 0
            val result = chain.proceed()
            safely(spec?.name ?: GlassSystemCatalog.NOW_BAR_CARD) {
                if (parent != null && result === parent) {
                    // 合成レイアウトでは追加された部分だけを探し、既存のシェードを再走査しない。
                    if (nowBarRootId != 0 && parent.id == nowBarRootId) observe(parent, GlassSystemCatalog.nowBarCard)
                    for (index in before until parent.childCount) observeInflated(parent.getChildAt(index), spec)
                } else if (result is View) {
                    observeInflated(result, spec)
                }
            }
            result
        }
        hooks += ModernHook.aroundMethod(show) { chain ->
            val result = chain.proceed()
            safely("dialog") { observeWindow((chain.thisObject as Dialog).window) }
            result
        }
        installNativePopups()
        installPopup(SAMSUNG_TOOLTIP) {
            tips = GlassSamsungTips({ if (allowsPanelGlass()) strength() else 0 }) {
                reportDrawn(SAMSUNG_TOOLTIP)
            }
        }
        installPopup(GlassSystemCatalog.BUBBLE_FLYOUT, ::installBubbleFlyout)
        if (canUseShadeBackdrop) runCatching { installShadeRefraction() }.onFailure {
            HookEntry.log("GLASS_SYSTEM_BACKDROP_UNAVAILABLE ${it.javaClass.simpleName}")
        }
        if (canUseShadeBackdrop) runCatching { installNotificationControls() }.onFailure {
            HookEntry.log("GLASS_NOTIFICATION_CONTROLS_UNAVAILABLE ${it.javaClass.simpleName}")
        }
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                if (retired) return
                reduceTransparency = reducedTransparency()
                refresh()
                onTransparencyChanged()
            }
        }
        app.contentResolver.registerContentObserver(Settings.System.getUriFor(REDUCE_TRANSPARENCY), false, observer)
        transparency = observer
        observeExistingShade()
        HookEntry.log("GLASS_SYSTEM_CATALOG_READY layouts=${catalog.size()}")
    }

    private fun catalogByName() = buildMap {
        for (index in 0 until catalog.size()) {
            val surface = catalog.valueAt(index)
            put(surface.name, surface)
        }
    }

    fun stateForReload(): Array<Any> = arrayOf(
        scopes.snapshotPairs().map { (view, scope) -> arrayOf(WeakReference(view), scope.spec.name) }.toTypedArray(),
        windows.snapshotValues().toTypedArray(),
    )

    fun reconnect(saved: Any?) {
        val state = saved as? Array<*> ?: return
        val known = catalogByName()
        for (item in (state.getOrNull(0) as? Array<*>).orEmpty()) {
            val pair = item as? Array<*> ?: continue
            val view = (pair.getOrNull(0) as? WeakReference<*>)?.get() as? View ?: continue
            val name = pair.getOrNull(1) as? String ?: continue
            if (name == GlassSystemCatalog.NOW_BAR_CARD) {
                observeNowBar(view)
                continue
            }
            (known[name] ?: GlassSystemCatalog.popupSurface(name))?.let { observe(view, it) }
        }
        for (item in (state.getOrNull(1) as? Array<*>).orEmpty()) {
            val window = (item as? WeakReference<*>)?.get() as? Window ?: continue
            observeWindow(window)
        }
    }

    fun close() {
        if (retired) return
        retired = true
        hooks.releaseHooks()
        main.removeCallbacksAndMessages(this)
        transparency?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
        transparency = null
        runCatching { tips?.close() }
        runCatching { hiddenPipMenu?.close() }
        for ((view, scope) in scopes.snapshotPairs()) {
            runCatching {
                view.removeOnAttachStateChangeListener(scope)
                scope.onViewDetachedFromWindow(view)
            }.onFailure { HookEntry.log("GLASS_SYSTEM_SCOPE_RETIRE ${it.javaClass.simpleName}") }
        }
        runCatching { pipControls?.close() }
            .onFailure { HookEntry.log("GLASS_PIP_CONTROLS_RETIRE ${it.javaClass.simpleName}") }
        scopes.clear()
        owners.clear()
        windows.clear()
        clearRefractions()
        notificationPlates.clear()
        nowBarCards.clear()
    }

    fun refresh() {
        tips?.refresh()
        scopes.snapshotValues().forEach { it.refresh() }
    }

    fun backdropChanged() {
        for ((view, plate) in refracting.snapshotPairs()) {
            if (plate.effect.pill == null) view.invalidate() else (view.parent as? View)?.invalidate()
        }
        notificationPlates.snapshotKeys().filter(View::isShown).forEach(View::invalidate)
    }

    fun allowsPanelGlass(): Boolean = !reduceTransparency && unlocked() && screenOn()

    private fun reportDrawn(name: String) {
        if (!loggedSurfaces.add(name)) return
        onSurface(name, GlassSurfaceStage.DRAWN)
        onDrawn()
    }

    private fun installBubbleFlyout() {
        val owner = DexSymbols.findClass("com.android.wm.shell.bubbles.BubbleFlyoutView", false, app.classLoader)
        val remaining = owner.getField("mPercentStillFlyout")
        val progress = owner.getField("mPercentTransitionedToDot")
        val tint = owner.getField("mFloatingBackgroundColor")
        val rect = owner.getField("mBgRect")
        val offsetX = owner.getField("mBgTranslationX")
        val offsetY = owner.getField("mBgTranslationY")
        val cardCorner = owner.getField("mCornerRadius")
        val dotCorner = owner.getField("mNewDotRadius")
        val draw = owner.getDeclaredMethod("onDraw", Canvas::class.java)
        hooks += ModernHook.aroundMethod(draw) { chain ->
            val view = chain.thisObject as View
            val canvas = chain.getArg(0) as Canvas
            val level = strength()
            val window = view.rootView.layoutParams as? WindowManager.LayoutParams
            if (level <= 0 || !allowsPanelGlass() || !main.looper.isCurrentThread ||
                !canvas.isHardwareAccelerated || window == null ||
                window.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
                return@aroundMethod chain.proceed()
            }
            val fade = ((remaining.getFloat(view) - .18f) / .7f).coerceIn(0f, 1f)
            val opacity = fade * fade * (3f - 2f * fade)
            val drawingLevel = (level * opacity).roundToInt()
            val original = tint.getInt(view)
            if (drawingLevel <= 0 || original ushr 24 == 0) return@aroundMethod chain.proceed()
            val alpha = ((original ushr 24) * (1f - .46f * opacity * level / 100f)).roundToInt()
            tint.setInt(view, (alpha shl 24) or (original and 0x00ffffff))
            val result = try {
                chain.proceed()
            } finally {
                tint.setInt(view, original)
            }
            safely(GlassSystemCatalog.BUBBLE_FLYOUT) {
                val bounds = rect.get(view) as RectF
                if (bounds.isEmpty) return@safely
                val dx = offsetX.getFloat(view)
                val dy = offsetY.getFloat(view)
                val moving = progress.getFloat(view).coerceIn(0f, 1f)
                val radius = cardCorner.getFloat(view) * (1f - moving) + dotCorner.getFloat(view) * moving
                material.draw(canvas, bounds.left + dx, bounds.top + dy, bounds.right + dx, bounds.bottom + dy,
                    radius, radius, drawingLevel, view.resources.configuration.isNightModeActive,
                    profile = GlassMaterial.Profile.SYSTEM_SURFACE)
                reportDrawn(GlassSystemCatalog.BUBBLE_FLYOUT)
            }
            result
        }
    }

    private fun installNativePopups() {
        for ((owner, name) in GlassSystemCatalog.popupMenus) {
            installPopup(name) {
                val type = DexSymbols.findClass(owner, false, app.classLoader)
                    .asSubclass(ListPopupWindow::class.java)
                val show = type.getDeclaredMethod("show")
                val quickEditor = name == "quick_panel_edit_popup"
                hooks += ModernHook.aroundMethod(show) { chain ->
                    val result = chain.proceed()
                    safely(name) {
                        val popup = chain.thisObject as ListPopupWindow
                        val list = popup.listView ?: return@safely
                        // Samsung は編集画面のビュー単位のぼかしを ListView 自体に設定する。
                        val plate = if (quickEditor) list else findPopupPlate(list) ?: list
                        observePopup(plate, name)
                    }
                    result
                }
            }
        }
        installPopup(GlassSystemCatalog.QS_TOOLTIP) {
            val tooltip = DexSymbols.findClass("com.android.systemui.qs.buttons.QSTooltipWindow", false, app.classLoader)
            val window = tooltip.getDeclaredField("mTipWindow").apply { isAccessible = true }
            val show = tooltip.getDeclaredMethod("showToolTip", View::class.java, java.lang.Integer.TYPE)
            hooks += ModernHook.aroundMethod(show) { chain ->
                val result = chain.proceed()
                safely(GlassSystemCatalog.QS_TOOLTIP) {
                    val popup = window.get(chain.thisObject) as? PopupWindow ?: return@safely
                    if (!popup.isShowing) return@safely
                    val content = popup.contentView ?: return@safely
                    val plate = findPopupPlate(content) ?: return@safely
                    observePopup(plate, GlassSystemCatalog.QS_TOOLTIP)
                }
                result
            }
        }
    }

    private fun installPopup(name: String, install: () -> Unit) {
        runCatching(install).onFailure {
            HookEntry.log("GLASS_SYSTEM_POPUP_UNAVAILABLE $name ${it.javaClass.simpleName}")
        }
    }

    private fun findPopupPlate(content: View): View? = generateSequence(content) { it.parent as? View }
        .firstOrNull { view ->
            val background = view.background ?: return@firstOrNull false
            background !is ColorDrawable || background.color ushr 24 != 0
        }

    private fun observePopup(view: View, name: String) {
        GlassSystemCatalog.popupSurface(name)?.let { observe(view, it) }
    }

    private data class Refraction(val name: String, val effect: GlassSystemSurfaceEffect, val media: Boolean)

    private fun putRefraction(target: View, plate: Refraction) {
        refracting.put(target, plate)?.let { subtractRefraction(it) }
        if (plate.effect.pill != null) refractingPills++
        if (plate.media) refractingMedia++
    }

    private fun subtractRefraction(plate: Refraction) {
        if (plate.effect.pill != null && refractingPills > 0) refractingPills--
        if (plate.media && refractingMedia > 0) refractingMedia--
    }

    private fun removeRefraction(target: View) {
        refracting.remove(target)?.let { subtractRefraction(it) }
        if (refracting.isEmpty()) {
            refractingPills = 0
            refractingMedia = 0
        }
    }

    private fun clearRefractions() {
        refracting.clear()
        refractingPills = 0
        refractingMedia = 0
    }

    private fun installNotificationControls() {
        val type = DexSymbols.findClass(
            "com.android.systemui.statusbar.notification.row.NotificationGuts", false, app.classLoader,
        )
        val draw = type.getDeclaredMethod("onDraw", Canvas::class.java)
        val background = type.getDeclaredField("mBackground").apply { isAccessible = true }
        val actualHeight = type.getDeclaredField("mActualHeight").apply { isAccessible = true }
        val clipTop = type.getDeclaredField("mClipTopAmount").apply { isAccessible = true }
        val clipBottom = type.getDeclaredField("mClipBottomAmount").apply { isAccessible = true }
        val bounds = Rect()
        hooks += ModernHook.aroundMethod(draw) { chain ->
            val result = chain.proceed()
            if (!main.looper.isCurrentThread) return@aroundMethod result
            val view = chain.thisObject as ViewGroup
            val scope = scopes[view] ?: return@aroundMethod result
            if (scope.spec.notificationControls != GlassSystemCatalog.NotificationControls.PLATE) return@aroundMethod result
            safely(scope.spec.name) {
                val level = scope.visibleStrength(view)
                if (level <= 0) return@safely
                val stock = background.get(view) as? Drawable ?: return@safely
                bounds.set(0, clipTop.getInt(view).coerceAtLeast(0), view.width,
                    actualHeight.getInt(view) - clipBottom.getInt(view).coerceAtLeast(0))
                if (!bounds.intersect(0, 0, view.width, view.height)) return@safely
                val stage = scope.drawNotificationControls(view, chain.getArg(0) as Canvas, bounds, stock, level)
                for (index in 0 until view.childCount) {
                    val child = view.getChildAt(index)
                    val childScope = scopes[child] ?: continue
                    if (child.isShown &&
                        childScope.spec.notificationControls == GlassSystemCatalog.NotificationControls.CONTENT) {
                        onSurface(childScope.spec.name, stage)
                    }
                }
            }
            result
        }
    }

    private fun installShadeRefraction() {
        val dispatch = ViewGroup::class.java.getDeclaredMethod("dispatchDraw", Canvas::class.java)
        val child = ViewGroup::class.java.getDeclaredMethod("drawChild", Canvas::class.java, View::class.java,
            Long::class.javaPrimitiveType)
        val groupHook = ModernHook.aroundMethod(dispatch) { chain ->
            if (!main.looper.isCurrentThread || refracting.isEmpty() || !unlocked() || lockScreenVisible() ||
                !screenOn() || reduceTransparency) return@aroundMethod chain.proceed()
            val group = chain.thisObject as ViewGroup
            val plate = refracting[group]
            if (plate != null && (!plate.media || group.findViewById<View>(artworkId)?.isShown != true)) {
                drawShadeBackdrop(group, chain.getArg(0) as Canvas, plate)
            }
            chain.proceed()
        }
        try {
            val childHook = ModernHook.aroundMethod(child) { chain ->
                if (!main.looper.isCurrentThread || (refractingPills == 0 && refractingMedia == 0) ||
                    refracting.isEmpty() || !unlocked() || lockScreenVisible() || !screenOn() ||
                    reduceTransparency) return@aroundMethod chain.proceed()
                val group = chain.thisObject as ViewGroup
                val plate = if (refractingMedia != 0) refracting[group] else null
                if (refractingPills == 0 && plate?.media != true) return@aroundMethod chain.proceed()
                val target = chain.getArg(1) as View
                val pill = if (refractingPills != 0 && (target is TextView || target is SeekBar)) refracting[target] else null
                if (pill?.effect?.pill != null) drawShadeBackdrop(target, chain.getArg(0) as Canvas, pill)
                val result = chain.proceed()
                if (plate?.media == true && target.id == artworkId) {
                    drawShadeBackdrop(group, chain.getArg(0) as Canvas, plate)
                }
                result
            }
            hooks += groupHook
            hooks += childHook
        } catch (error: Throwable) {
            groupHook.unhook()
            throw error
        }
    }

    private fun drawShadeBackdrop(view: View, canvas: Canvas, plate: Refraction) = safely(plate.name) {
        if (retired || GlassLegacyQuickTiles.ownsActiveBackground(view)) return@safely
        val source = panelBackdrop()
        if (!unlocked() || lockScreenVisible() || !screenOn() || reduceTransparency) return@safely
        val layout = view.rootView.layoutParams as? WindowManager.LayoutParams ?: return@safely
        if (layout.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) return@safely
        val refracted = if (plate.effect.pill != null) plate.effect.drawPill(view, canvas, source)
            else source != null && plate.effect.drawBackdrop(view, canvas, source, if (plate.media) 0.46f else 0.78f)
        if (refracted && loggedRefractions.add(plate.name)) {
            HookEntry.log("GLASS_SYSTEM_SURFACE_REFRACTION ${plate.name}")
            onSurface(plate.name, GlassSurfaceStage.REFRACTED)
        }
    }

    private fun observeInflated(view: View, spec: GlassSystemCatalog.Surface?) {
        observeNowBar(view)
        if (spec != null) observe(view, spec)
    }

    private fun observeNowBar(root: View) {
        if (nowBarRootId == 0 || root !is ViewGroup) return
        val container = root.findViewById<View>(nowBarRootId) as? ViewGroup ?: return
        observe(container, GlassSystemCatalog.nowBarCard)
    }

    private fun observe(view: View, spec: GlassSystemCatalog.Surface) {
        if (retired) return
        if (Looper.myLooper() != main.looper) {
            main.postDelayed({ safely(spec.name) { observe(view, spec) } }, this, 0L)
            return
        }
        if (scopes.containsKey(view)) return
        onSurface(spec.name, GlassSurfaceStage.FOUND)
        val scope = Scope(view, spec)
        scopes[view] = scope
        view.addOnAttachStateChangeListener(scope)
        if (view.isAttachedToWindow) scope.onViewAttachedToWindow(view)
    }

    private fun observeWindow(window: Window?) {
        if (retired) return
        if (Looper.myLooper() != main.looper) {
            main.postDelayed({ safely("dialog") { observeWindow(window) } }, this, 0L)
            return
        }
        val decor = window?.peekDecorView() ?: return
        val attached = scopes.snapshotValues().filter {
            it.spec.dialog && it.view.get()?.let { root -> root.isAttachedToWindow && root.rootView === decor } == true
        }
        if (attached.isEmpty()) return
        windows[decor] = WeakReference(window)
        attached.forEach {
            it.resolvePill(decor)
            it.refresh()
        }
    }

    private fun observeExistingShade() = safely("existing shade") {
        val known = catalogByName()
        val type = DexSymbols.findClass("android.view.WindowManagerGlobal")
        val global = type.getMethod("getInstance").invoke(null)
        val roots = type.getMethod("getWindowViews").invoke(global) as? List<*> ?: return@safely
        for (root in roots.filterIsInstance<View>()) {
            observeNowBar(root)
            for (name in EXISTING_CHIPS) {
                val spec = known[name] ?: continue
                val id = spec.targets.single().id
                root.findViewById<View>(id)?.let { observe(it, spec) }
            }
            if (root.javaClass.name != SHADE_ROOT) continue
            fun find(name: String): View? {
                val id = viewId(name)
                return if (id == 0) null else root.findViewById(id)
            }
            for ((layout, id) in EXISTING_LOCKSCREEN) {
                val spec = known[layout] ?: continue
                find(id)?.let { observe(it, spec) }
            }
            // 折りたたみ・展開・ミラーには同じ ID のバーが複数ある。再接続時だけ全件を拾う。
            val plates = EXISTING_PANEL_PLATES.mapNotNull { (layout, name) ->
                val spec = known[layout] ?: return@mapNotNull null
                val id = viewId(name)
                if (id != 0) id to spec else null
            }.toMap()
            fun visit(view: View) {
                plates[view.id]?.let { observe(view, it) }
                if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
            }
            visit(root)
            find("qs_detail_container")?.let { view ->
                known["sec_qs_detail_container"]?.let { observe(view, it) }
            }
            find("sec_qs_media_controls")?.let { view ->
                val layout = if (find("sec_qs_media_drag_and_drop") != null) "oneui_90_sec_media_view" else "sec_media_view"
                known[layout]?.let { observe(view, it) }
            }
            val footer = generateSequence(find("dismiss_text")) { it.parent as? View }
                .firstOrNull { it.javaClass.name == SHADE_FOOTER }
            if (footer != null) known["notification_2025_footer"]?.let { observe(footer, it) }
        }
    }

    private fun reducedTransparency() =
        Settings.System.getInt(app.contentResolver, REDUCE_TRANSPARENCY, 0) != 0

    private fun safely(name: String, work: () -> Unit) {
        try {
            work()
        } catch (error: Exception) {
            if (loggedSurfaces.add("error:$name")) {
                HookEntry.log("GLASS_SYSTEM_SURFACE_UNAVAILABLE $name ${error.javaClass.simpleName}")
            }
        }
    }

    private inner class Scope(root: View, val spec: GlassSystemCatalog.Surface) :
        View.OnAttachStateChangeListener, View.OnLayoutChangeListener, ViewTreeObserver.OnPreDrawListener,
        ViewTreeObserver.OnGlobalLayoutListener {
        val view = WeakReference(root)
        private val effects = WeakHashMap<View, GlassSystemSurfaceEffect>()
        private val blur = DialogBlur()
        private val notificationEffect by lazy { GlassSystemSurfaceEffect(material, false) }
        private var notificationStage = GlassSurfaceStage.FOUND
        private var panelObserver: ViewTreeObserver? = null
        private var firstDraw: OneShotPreDrawListener? = null
        private var panelStrength = -1
        private val hasPipButtons = spec.targets.any { it.pipButton }
        private val isPipMenu = spec.name == "pip_menu" || spec.name == "sem_pip_menu"
        private val isQuickBar = isQuickBarLayout(spec.name)
        private val isBrightness = spec.name == GlassSystemCatalog.BRIGHTNESS
        private val nowBarTargets = if (spec.name == GlassSystemCatalog.NOW_BAR_CARD) ArrayList<View>() else null
        private var pill: QuickPill? = null
        private val watchPanel = isQuickBar || spec.name in EXISTING_PANEL_PLATES
        private var pipProgress: GlassPipProgress? = null
        // 制御部とコンテナの準備前にメニューが開いたときは後続フレームで再試行する。
        private var pipProgressAttempts = 0
        private var checkedPipUnlock = false

        override fun onViewAttachedToWindow(view: View) {
            if (retired) return
            if (nowBarTargets != null) {
                if (panelObserver != null) return
                // サイズを変えずに枠や角丸だけを更新するため、描画直前にカードを同期する。
                panelObserver = view.viewTreeObserver.also { it.addOnPreDrawListener(this) }
                return
            }
            resolvePill(view.rootView)
            if (spec.notificationControls == GlassSystemCatalog.NotificationControls.PLATE) notificationPlates[view] = Unit
            view.addOnLayoutChangeListener(this)
            panelObserver = view.viewTreeObserver.also { observer ->
                observer.addOnGlobalLayoutListener(this)
                if (isPipMenu || watchPanel) observer.addOnPreDrawListener(this)
            }
            firstDraw?.removeListener()
            firstDraw = OneShotPreDrawListener.add(view, ::refresh)
        }

        fun resolvePill(decor: View) {
            if (!isBrightness && spec.name != GlassSystemCatalog.MEDIA_BUTTONS) return
            val hasPanel = isBrightness && ((parentPanelId != 0 && decor.findViewById<View>(parentPanelId) != null) ||
                (samsungParentPanelId != 0 && decor.findViewById<View>(samsungParentPanelId) != null))
            pill = shadePill(spec.name, decor.javaClass.name == SHADE_ROOT, windows[decor]?.get()?.isFloating == true,
                hasPanel)
        }

        private fun target(root: View, anchor: GlassSystemCatalog.Target): View? {
            val view = if (anchor.id == 0) root else root.findViewById<View>(anchor.id) ?: return null
            return when (pill) {
                // 内側の丸角コンテナや左右の余白を含めず、実際にトラックを描く子を選ぶ。
                QuickPill.BRIGHTNESS -> if (sliderId != 0) view.findViewById<View>(sliderId) as? SeekBar else null
                QuickPill.BUTTON -> view as? TextView
                null -> if (isBrightness || spec.name == GlassSystemCatalog.MEDIA_BUTTONS) null else view
            }
        }

        override fun onViewDetachedFromWindow(view: View) {
            firstDraw?.removeListener()
            firstDraw = null
            if (spec.notificationControls == GlassSystemCatalog.NotificationControls.PLATE) notificationPlates.remove(view)
            if (nowBarTargets == null) view.removeOnLayoutChangeListener(this)
            panelObserver?.takeIf { it.isAlive }?.let { observer ->
                if (nowBarTargets == null) observer.removeOnGlobalLayoutListener(this)
                if (isPipMenu || watchPanel || nowBarTargets != null) observer.removeOnPreDrawListener(this)
            }
            panelObserver = null
            panelStrength = -1
            pipProgress?.close()
            pipProgress = null
            pipProgressAttempts = 0
            checkedPipUnlock = false
            restore()
        }

        override fun onPreDraw(): Boolean {
            if (retired || panelObserver == null) return true
            if (nowBarTargets != null) {
                refresh()
                return true
            }
            if (watchPanel) onGlobalLayout()
            if (isPipMenu) {
                val root = view.get()
                if (pipProgress == null && pipProgressAttempts < MAX_PIP_PROGRESS_ATTEMPTS && root != null &&
                    visibleStrength(root) > 0
                ) {
                    pipProgressAttempts++
                    pipProgress = GlassPipProgress.attach(root, pipSeekInput) { !retired && visibleStrength(root) > 0 }
                    if (pipProgress == null && pipProgressAttempts == MAX_PIP_PROGRESS_ATTEMPTS) {
                        HookEntry.log("GLASS_PIP_PROGRESS_NOT_ATTACHED")
                    }
                }
                pipProgress?.updateVisibility()
                effects.snapshotKeys().forEach { pipControls?.refreshArtwork(it) }
            }
            return true
        }

        override fun onGlobalLayout() {
            val root = view.get() ?: return
            val current = visibleStrength(root)
            // バーの背景は寸法や強度が変わらないまま登録・解除されることがある。
            if (current != panelStrength || ((hasPipButtons || isQuickBar) && current > 0 && targetsChanged(root))) refresh()
        }

        private fun targetsChanged(root: View): Boolean {
            var retained = 0
            for (anchor in spec.targets) {
                val target = target(root, anchor) ?: continue
                val effect = effects[target]
                if (effect?.pillChanged(target) == true) return true
                val hasEffect = effect != null
                if (hasEffect) retained++
                val visible = target.isShown && target.width > 0 && target.height > 0
                val owned = isQuickBar && GlassLegacyQuickTiles.ownsActiveBackground(target)
                if (needsSurfaceRefresh(visible, owned, hasEffect)) return true
            }
            // メディアバーには複数の対象がある。削除・交換された列の効果だけが残る場合も解放する。
            return isQuickBar && !(isBrightness && pill == null) && retained < effects.size
        }

        override fun onLayoutChange(
            v: View, left: Int, top: Int, right: Int, bottom: Int,
            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
        ) = refresh()

        private fun hasLockMediaAncestor(root: View): Boolean {
            var parent = root.parent as? View
            while (parent != null) {
                if (parent.javaClass.name == LOCK_MEDIA_CONTAINER) return true
                parent = parent.parent as? View
            }
            return false
        }

        fun visibleStrength(root: View): Int {
            val locked = lockScreenVisible()
            val onLock = spec.lockScreen || (locked && spec.name in MEDIA_LAYOUTS && hasLockMediaAncestor(root))
            val level = when {
                onLock && locked -> lockStrength()
                pill != null && !locked && unlocked() -> quickStrength()
                !onLock && !locked && unlocked() -> strength()
                else -> 0
            }
            if (level <= 0 || reduceTransparency || !screenOn() || !root.isAttachedToWindow || !root.isShown) return 0
            val layout = root.rootView.layoutParams as? WindowManager.LayoutParams
            if (layout == null || layout.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) return 0
            return level
        }

        fun drawNotificationControls(root: ViewGroup, canvas: Canvas, bounds: Rect, stock: Drawable,
            level: Int): GlassSurfaceStage {
            val refracted = notificationEffect.drawNotificationControls(root, canvas, bounds, stock, level, panelBackdrop())
            val stage = if (refracted) GlassSurfaceStage.REFRACTED else GlassSurfaceStage.DRAWN
            if (stage > notificationStage) {
                notificationStage = stage
                onSurface(spec.name, stage)
                onDrawn()
            }
            return stage
        }

        fun refresh() = safely(spec.name) {
            val root = view.get() ?: return@safely
            if (retired) return@safely
            if (hasPipButtons && !checkedPipUnlock && !unlocked() && !lockScreenVisible() &&
                root.width > 0 && root.isShown && screenOn()) {
                // SystemUI の再読み込み後は USER_PRESENT の再通知なしでロック解除が継続する場合がある。
                checkedPipUnlock = true
                refreshUnlock()
            }
            val level = visibleStrength(root)
            if (nowBarTargets != null) {
                if (level > 0) refreshNowBar(root, level, nowBarTargets)
                else if (effects.isNotEmpty()) restore()
                return@safely
            }
            panelStrength = level
            if (spec.notificationControls != null) {
                if (spec.notificationControls == GlassSystemCatalog.NotificationControls.PLATE) root.invalidate()
                return@safely
            }
            if (level <= 0) {
                restore()
                return@safely
            }
            val kept = mutableSetOf<View>()
            var styled = false
            for (anchor in spec.targets) {
                val target = target(root, anchor) ?: continue
                styled = apply(target, level, anchor.cornerDp, kept, anchor.keepFill,
                    anchor.powerActionIcon, anchor.shadeBackdrop, anchor.pipButton) || styled
            }
            if (spec.dialog && pill == null) {
                val decor = root.rootView
                val window = windows[decor]?.get()
                if (!styled) {
                    val panel = decor.findViewById<View>(parentPanelId)
                        ?: decor.findViewById<View>(samsungParentPanelId)
                    if (panel != null) styled = apply(panel, level, 0, kept)
                    if (!styled && window?.isFloating == true) {
                        styled = apply(decor, level, 0, kept)
                        if (!styled && panel != null) styled = apply(panel, level, 24, kept)
                    }
                }
                if (styled && window != null && decor !in kept) {
                    if (blur.apply(window, level)) onSurface(spec.name, GlassSurfaceStage.NATIVE_BLUR)
                } else blur.restore()
            }
            effects.snapshotKeys().filterNot(kept::contains).forEach { release(it) }
        }

        private fun refreshNowBar(root: View, level: Int, targets: MutableList<View>) {
            try {
                nowBarCards.collect(root, targets)
                // 先に古い枠を外す。対象が変わらないフレームでは一覧のコピーも不要。
                if (effects.size != targets.size || targets.any { it !in effects }) {
                    effects.snapshotKeys().forEach { if (it !in targets) release(it) }
                }
                for (target in targets) {
                    // プラグインが管理する透明な枠と背景の不透明度は維持する。
                    if (!apply(target, level, 28, keepFill = true) && target in effects) release(target)
                }
            } finally {
                targets.clear()
            }
        }

        private fun apply(
            target: View,
            level: Int,
            corner: Int,
            kept: MutableSet<View>? = null,
            keepFill: Boolean = false,
            powerActionIcon: Boolean = false,
            shadeBackdrop: Boolean = false,
            pipButton: Boolean = false,
        ): Boolean {
            if (GlassLegacyQuickTiles.ownsActiveBackground(target)) return false
            if (owners[target]?.let { it !== this } == true) return false
            val effect = effects.getOrPut(target) {
                GlassSystemSurfaceEffect(material, powerActionIcon, pipButton,
                    quickBar = if (isQuickBar) target else null, pill = pill) {
                    if (loggedSurfaces.add(spec.name)) {
                        HookEntry.log("GLASS_SYSTEM_SURFACE_DRAWN ${spec.name}")
                        onSurface(spec.name, GlassSurfaceStage.DRAWN)
                    }
                    if (pill != null) onQuickDrawn() else if (lockScreenVisible()) onLockDrawn() else onDrawn()
                }
            }
            if (!effect.update(target, level, corner, keepFill, boundedPlate = corner > 0)) return false
            if (pipButton) pipControls?.attach(target, effect)
            if (shadeBackdrop && canUseShadeBackdrop && (target is ViewGroup || pill != null)) {
                val existing = refracting[target]
                if (existing == null || existing.effect !== effect || existing.name != spec.name) {
                    putRefraction(target, Refraction(spec.name, effect, spec.name in MEDIA_LAYOUTS))
                }
            }
            kept?.add(target)
            if (nowBarTargets == null && target !== view.get() && owners[target] !== this) {
                target.addOnLayoutChangeListener(this)
            }
            owners[target] = this
            return true
        }

        private fun restore() {
            effects.snapshotKeys().forEach { release(it) }
            blur.restore()
        }

        private fun release(target: View) {
            pipControls?.detach(target)
            effects.remove(target)?.restore(target)
            if (nowBarTargets == null && target !== view.get()) target.removeOnLayoutChangeListener(this)
            removeRefraction(target)
            if (owners[target] === this) owners.remove(target)
        }
    }

    /** テーマで背景ぼかしが許可されたウィンドウだけに標準の合成処理を使う。 */
    private inner class DialogBlur {
        private var owner = WeakReference<Window>(null)
        private var appliedRadius = 0

        fun apply(window: Window, strength: Int): Boolean {
            val radiusField = WindowBlurRadius.field(window.javaClass) ?: return false
            val old = owner.get()
            if (old !== window) restore()
            val windowManager = window.context.getSystemService(WindowManager::class.java)
            val currentRadius = radiusField.getInt(window)
            if (windowManager?.isCrossWindowBlurEnabled != true || (currentRadius != 0 && currentRadius != appliedRadius)) {
                restore()
                return false
            }
            if (!supportsBlur(window)) return false
            val radius = ((5f + strength * 0.12f) * window.context.resources.displayMetrics.density).roundToInt()
            if (radius != currentRadius) window.setBackgroundBlurRadius(radius)
            owner = WeakReference(window)
            appliedRadius = radius
            return radiusField.getInt(window) == radius
        }

        private fun supportsBlur(window: Window): Boolean {
            val value = TypedValue()
            return window.isFloating &&
                window.context.theme.resolveAttribute(android.R.attr.windowIsTranslucent, value, true) &&
                value.type == TypedValue.TYPE_INT_BOOLEAN && value.data != 0
        }

        fun restore() {
            val window = owner.get()
            owner.clear()
            if (window != null && appliedRadius > 0 && WindowBlurRadius.field(window.javaClass)?.getInt(window) == appliedRadius) {
                window.setBackgroundBlurRadius(0)
            }
            appliedRadius = 0
        }
    }

    companion object {
        private const val MAX_PIP_PROGRESS_ATTEMPTS = 30
        private const val REDUCE_TRANSPARENCY = "accessibility_reduce_transparency"
        private const val SHADE_ROOT = "com.android.systemui.shade.NotificationShadeWindowView"
        private const val SHADE_FOOTER = "com.android.systemui.statusbar.notification.footer.ui.view.FooterView"
        private const val LOCK_MEDIA_CONTAINER = "com.android.systemui.statusbar.notification.stack.MediaContainerView"
        private val MEDIA_LAYOUTS = setOf("oneui_90_sec_media_view", "sec_media_view")
        private val EXISTING_LOCKSCREEN = mapOf(
            "keyguard_sec_affordance_view_left" to "left_shortcut_area",
            "keyguard_sec_affordance_view_right" to "right_shortcut_area",
            "ongoing_nowbar_view" to "ongoing_activity_nowbar_view",
        )
        val EXISTING_PANEL_PLATES = mapOf(
            GlassSystemCatalog.BRIGHTNESS to "brightness_slider",
            GlassSystemCatalog.MEDIA_BUTTONS to "media_device_bar",
            "status_bar_notification_dnd_status" to "notification_dnd_status_text_icon_container",
            "qs_panel_multi_sim_preffered_slot" to "qs_multi_sim_preffered_slot",
            "sec_status_bar_notification_shelf" to "notification_shelf_text_area",
        )
        private val EXISTING_CHIPS = listOf("ongoing_activity_chip_content", "sec_ongoing_activity_chip_item",
            "samsung_ongoing_call_chip", "samsung_ongoing_cast_chip")
    }
}
