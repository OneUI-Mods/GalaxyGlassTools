package net.ryuya_dev.galaxyglass

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.view.RoundedCorner
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.RelativeLayout
import androidx.annotation.RequiresApi
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.Executor
import kotlin.math.roundToInt

/** ドラッグで消えるアイコン自身は追跡せず、同じ列の親は一度だけ記録する。 */
internal inline fun <T : Any> MutableList<WeakReference<T>>.recordDockIconHost(icon: T, parentOf: (T) -> T?) {
    val parent = parentOf(icon) ?: return
    if (none { it.get() === parent }) add(WeakReference(parent))
}

/** ドック自身の手前までの不透明度を列ごとに求め、最もよく見える列に合わせる。 */
internal inline fun <T : Any> computeDockContentAlpha(
    host: T,
    iconHosts: List<WeakReference<T>>,
    parentOf: (T) -> T?,
    isVisible: (T) -> Boolean,
    alphaOf: (T) -> Float,
): Float {
    var maximum = -1f
    rows@ for (index in iconHosts.indices) {
        var current = iconHosts[index].get() ?: continue
        var product = 1f
        while (current !== host) {
            product = if (isVisible(current)) combineDockAlpha(product, alphaOf(current)) else 0f
            // 非表示の列でも、別の階層に移っていたら集計から除外する。
            current = parentOf(current) ?: continue@rows
        }
        if (product == 1f) return 1f
        maximum = maxOf(maximum, product)
    }
    return if (maximum < 0f) 1f else maximum
}

internal fun combineDockAlpha(ancestorAlpha: Float, contentAlpha: Float): Float =
    if (ancestorAlpha.isNaN() || contentAlpha.isNaN()) 0f
    else ancestorAlpha.coerceIn(0f, 1f) * contentAlpha.coerceIn(0f, 1f)

/** 標準アイコン列の配置やタップ領域を変えずにドックを装飾する。 */
@RequiresApi(33)
internal class CompactGlassDock(
    context: Context,
    loader: ClassLoader,
    private val main: Handler,
    private val worker: Executor,
    private val level: () -> Int,
    private val dark: () -> Boolean,
    private val material: GlassMaterial,
    private val onDrawn: () -> Unit,
    contract: GlassDockContract? = null,
) {
    private val iconView = contract?.iconCenter?.declaringClass
        ?: DexSymbols.findClass("com.honeyspace.ui.common.iconview.IconViewImpl", false, loader)
    private val iconCenter = contract?.iconCenter ?: iconView.getMethod("getCenterPosition")
    private val iconStyle = contract?.iconStyle ?: iconView.getMethod("getItemStyle")
    private val itemSize = contract?.itemSize ?: iconStyle.returnType.getMethod("getItemSize")
    private val holders = WeakHashMap<ViewGroup, Dock>()
    private val nativeBlur = runCatching { NativeBlur() }.getOrNull()
    private val wallpaperReader = runCatching { GlassDockWallpaper.Reader(context) }.onFailure {
        HookEntry.log("GLASS_HOME_DOCK_WALLPAPER_UNAVAILABLE ${it.javaClass.simpleName}")
    }.getOrNull()
    private var failed = false
    private val wallpaperMonitor: GlassDockWallpaperMonitor = GlassDockWallpaperMonitor(loader, main) { scale, animating ->
        for (dock in holders.snapshotValues()) dock.onWallpaperScaleChanged(scale, animating)
    }

    fun watch(view: ViewGroup) {
        if (view in holders) return
        val dock = Dock(view)
        holders[view] = dock
        view.addOnAttachStateChangeListener(dock.attachment)
        if (view.isAttachedToWindow) dock.start()
    }

    fun close() {
        wallpaperMonitor.close()
        for ((view, dock) in holders.snapshotPairs()) {
            view.removeOnAttachStateChangeListener(dock.attachment)
            dock.stop()
        }
        holders.clear()
    }

    fun refresh() = holders.snapshotValues().forEach { it.refresh() }

    fun wallpaperChanged() = holders.snapshotValues().forEach { it.wallpaperChanged() }

    fun clearBackdrops() = holders.snapshotValues().forEach { it.clearBackdrop() }

    fun stopTransition() = holders.snapshotValues().forEach { it.stopTransition() }

    fun followTransition() = holders.snapshotValues().forEach { it.followTransition() }

    private inner class Dock(view: ViewGroup) {
        private val host = WeakReference(view)
        private val density = view.resources.displayMetrics.density
        private val iconRow = Rect()
        private var iconHosts = emptyList<WeakReference<View>>()
        private val plateBounds = Rect()
        private val hostOffset = IntArray(2)
        private var largestIcon = 0
        private var plateCorner = 0f
        private val listener = ViewTreeObserver.OnGlobalLayoutListener { update() }
        private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener {
            plate?.followTransition()
        }
        private val visibilityListener = ViewTreeObserver.OnWindowVisibilityChangeListener { visibility ->
            if (visibility == View.VISIBLE) followTransition() else stopTransition()
        }
        private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            plate?.alignBackdrop()
            true
        }
        private val retryLayout = Runnable { update(keepDuringLayout = false) }
        private val scrollListener = ViewTreeObserver.OnScrollChangedListener { plate?.wallpaperMoved() }
        private var observer: ViewTreeObserver? = null
        private var plate: Plate? = null
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = start()
            override fun onViewDetachedFromWindow(view: View) = stop()
        }

        fun start() {
            val view = host.get() ?: return
            val tree = view.viewTreeObserver
            if (observer !== tree && tree.isAlive) {
                removeListeners()
                tree.addOnGlobalLayoutListener(listener)
                tree.addOnWindowFocusChangeListener(focusListener)
                if (Build.VERSION.SDK_INT >= 34) tree.addOnWindowVisibilityChangeListener(visibilityListener)
                tree.addOnPreDrawListener(preDrawListener)
                tree.addOnScrollChangedListener(scrollListener)
                observer = tree
            }
            update()
        }

        fun stop() {
            removeListeners()
            restore()
        }

        private fun removeListeners() {
            observer?.takeIf { it.isAlive }?.run {
                removeOnGlobalLayoutListener(listener)
                removeOnWindowFocusChangeListener(focusListener)
                if (Build.VERSION.SDK_INT >= 34) removeOnWindowVisibilityChangeListener(visibilityListener)
                removeOnPreDrawListener(preDrawListener)
                removeOnScrollChangedListener(scrollListener)
            }
            observer = null
        }

        fun refresh() {
            // 寸法が変わると update 内でも背景を更新するため、先に再試行を許可する。
            plate?.retryIfTransientFailure()
            update()
            if (host.get()?.windowVisibility != View.VISIBLE) return
            plate?.updateBackdrop()
            plate?.invalidateSelf()
        }

        fun wallpaperChanged() = plate?.wallpaperMoved(wallpaperChanged = true)

        fun clearBackdrop() = plate?.clearBackdrop()

        fun stopTransition() = plate?.stopTransition()

        fun followTransition() {
            if (host.get()?.windowVisibility != View.VISIBLE) return
            if (plate == null) update()
            plate?.followTransition()
        }

        fun onWallpaperScaleChanged(scale: Float, animating: Boolean) = plate?.onWallpaperScaleChanged(scale, animating)

        fun update(keepDuringLayout: Boolean = true) {
            val view = host.get() ?: return
            if (level() <= 0 || failed || !view.isAttachedToWindow || view.display?.displayId != 0) {
                restore()
                return
            }
            if (view.windowVisibility != View.VISIBLE) return
            // Home Up が背景を用意している場合はプレートを重ねない。
            if (view.background !== plate) {
                restore()
                if (view.background != null) return
            }
            try {
                if (!measure(view)) {
                    // 列が非表示の間は再計測できなくても描画面を維持する。
                    if (plate != null && (!view.isShown || contentAlpha() == 0f)) return
                    if (plate != null && (keepDuringLayout || plate?.transitionActive == true)) {
                        // ホームの遷移中は一時的にアイコン列を測定できないことがある。
                        if (!main.hasCallbacks(retryLayout)) main.postDelayed(retryLayout, 280L)
                    } else {
                        restore()
                    }
                    return
                }
                main.removeCallbacks(retryLayout)
                val current = plate ?: Plate(view, ::contentAlpha).also {
                    plate = it
                    setBackground(view, it)
                }
                current.update(plateBounds, plateCorner, level())
            } catch (error: Exception) {
                failed = true
                restore()
                HookEntry.log("GLASS_DOCK_UNAVAILABLE ${error.javaClass.simpleName}")
            }
        }

        // ホームの拡大縮小や平行移動は背景の採取位置だけに反映し、プレートの寸法には含めない。
        private fun layoutOffsetInAncestor(view: View, ancestor: View, out: IntArray): Boolean {
            var current = view
            var x = 0
            var y = 0
            while (current !== ancestor) {
                val parent = current.parent as? View ?: return false
                x += current.left - parent.scrollX
                y += current.top - parent.scrollY
                current = parent
            }
            out[0] = x
            out[1] = y
            return true
        }

        private fun measure(view: ViewGroup): Boolean {
            if (view.width <= 0 || view.height <= 0) return false
            val root = view.rootView
            if (!layoutOffsetInAncestor(view, root, hostOffset)) return false
            val hostLeft = hostOffset[0]
            val hostTop = hostOffset[1]
            iconRow.setEmpty()
            largestIcon = 0
            val measuredHosts = mutableListOf<WeakReference<View>>()
            measureChildren(view, 0, 0, measuredHosts)
            if (iconRow.isEmpty) return false
            // 遷移中に列を測れないときは、直前の列の非表示状態を引き続き参照する。
            iconHosts = measuredHosts
            val insets = view.rootWindowInsets
            val nav = insets?.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
            val frameLeft = ((nav?.left ?: 0) - hostLeft).coerceAtLeast(0)
            val frameRight = (root.width - (nav?.right ?: 0) - hostLeft).coerceAtMost(view.width)
            val frameBottom = (root.height - (nav?.bottom ?: 0) - hostTop).coerceAtMost(view.height)
            if (frameLeft >= frameRight || frameBottom <= 0 || iconRow.left < frameLeft ||
                iconRow.right > frameRight || iconRow.top < 0 || iconRow.bottom > frameBottom) return false

            // iOS 27 の縦画面幅 402 pt では、プレートの端は 17 pt、アイコンは 80 pt。
            // プレートの高さはアイコンの高さに上下それぞれ（35 − 17 ＋ 8）pt を加える。
            val scale = largestIcon / 80f
            val side = (17 * scale).roundToInt().coerceAtMost(
                minOf(iconRow.left - frameLeft, frameRight - iconRow.right),
            )
            val verticalPadding = 26 * scale
            val height = (iconRow.height() + 2 * verticalPadding).roundToInt().coerceAtMost(frameBottom)
            val top = (iconRow.exactCenterY() - height / 2f).roundToInt().coerceIn(0, frameBottom - height)
            plateBounds.set(frameLeft + side, top, frameRight - side, top + height)
            val displayCorner = maxOf(
                insets?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0,
                insets?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0,
            )
            val preferredCorner = maxOf(displayCorner - side.toFloat(), largestIcon * 0.26f + verticalPadding)
            plateCorner = (preferredCorner - 6 * scale).roundToInt()
                .coerceIn(0, minOf(plateBounds.width(), height) / 2).toFloat()
            return !plateBounds.isEmpty
        }

        private fun contentAlpha(): Float {
            val view = host.get() ?: return 1f
            return computeDockContentAlpha(
                view, iconHosts, { it.parent as? View }, { it.visibility == View.VISIBLE }, { it.alpha },
            )
        }

        private fun measureChildren(
            parent: ViewGroup, offsetX: Int, offsetY: Int, measuredHosts: MutableList<WeakReference<View>>,
        ) {
            val originX = offsetX - parent.scrollX
            val originY = offsetY - parent.scrollY
            for (index in 0 until parent.childCount) {
                val child = parent.getChildAt(index)
                measureIcon(child, originX + child.left, originY + child.top, measuredHosts)
            }
        }

        private fun measureIcon(
            child: View, offsetX: Int, offsetY: Int, measuredHosts: MutableList<WeakReference<View>>,
        ) {
            if (child.visibility != View.VISIBLE || child.width <= 0 || child.height <= 0) return
            if (iconView.isInstance(child)) {
                measuredHosts.recordDockIconHost(child) { it.parent as? View }
                val style = iconStyle.invoke(child) ?: return
                val size = itemSize.invoke(style) as Int
                val center = iconCenter.invoke(child) as? Point ?: return
                if (size <= 0 || size > 128 * density) return
                val left = offsetX + center.x - size / 2
                val top = offsetY + center.y - size / 2
                iconRow.union(left, top, left + size, top + size)
                largestIcon = maxOf(largestIcon, size)
                return
            }
            if (child is ViewGroup) measureChildren(child, offsetX, offsetY, measuredHosts)
        }

        private fun restore() {
            main.removeCallbacks(retryLayout)
            val current = plate ?: return
            plate = null
            current.close()
            val view = host.get() ?: return
            if (view.background === current) setBackground(view, null)
        }

        private fun setBackground(view: ViewGroup, background: Drawable?) {
            val start = view.paddingStart
            val top = view.paddingTop
            val end = view.paddingEnd
            val bottom = view.paddingBottom
            view.background = background
            if (start != view.paddingStart || top != view.paddingTop || end != view.paddingEnd || bottom != view.paddingBottom) {
                view.setPaddingRelative(start, top, end, bottom)
            }
        }
    }

    private inner class Plate(view: View, private val contentAlpha: () -> Float) : Drawable(), Drawable.Callback {
        private val view = WeakReference(view)
        private val rect = Rect()
        private val density = view.resources.displayMetrics.density
        private val blur = runCatching { nativeBlur?.create(view) }.getOrNull()?.apply { callback = this@Plate }
        private var lens = wallpaperReader?.let { runCatching { GlassLens(density) }.getOrNull() }
        private val wallpaper = wallpaperReader?.takeIf { lens != null }?.let {
            GlassDockWallpaper(view, main, worker, it, ::backdropChanged)
        }
        private val stream = (view as? RelativeLayout)?.let {
            GlassDockStream.create(it, main, worker, material, ::streamChanged, contentAlpha)?.apply {
                onWallpaperScaleChanged(wallpaperMonitor.currentScale, wallpaperMonitor.animating)
            }
        }
        private var strength = -1
        private var lastContentAlpha = 1f
        private var corner = 0f
        private var reported = false
        private var lensReported = false

        fun update(bounds: Rect, corner: Float, strength: Int) {
            if (rect == bounds && this.corner == corner && this.strength == strength) return
            val moved = rect != bounds
            rect.set(bounds)
            this.corner = corner
            this.strength = strength
            if (blur != null) {
                blur.bounds = rect
                nativeBlur?.configure(blur, (density * (3.0f + strength * 0.12f)).roundToInt(), corner)
            }
            if (moved || stream != null) updateBackdrop()
            invalidateSelf()
        }

        fun retryIfTransientFailure() = stream?.retryIfTransientFailure()

        fun updateBackdrop() {
            stream?.update(rect, corner, strength, dark())
            if (stream?.supported != true) wallpaper?.update(rect)
            backdropChanged()
        }

        val transitionActive get() = stream?.transitionActive == true

        fun alignBackdrop() {
            stream?.align()
            if (stream?.ownsPlate != true) syncContentAlpha()
        }

        private fun syncContentAlpha(): Float {
            val alpha = contentAlpha()
            if (alpha != lastContentAlpha) {
                lastContentAlpha = alpha
                blur?.alpha = (alpha * 255f).roundToInt().coerceIn(0, 255)
                // 子の透明度だけが変わっても、親の背景は自動で再描画されない。
                invalidateSelf()
            }
            return alpha
        }

        fun onWallpaperScaleChanged(scale: Float, animating: Boolean) = stream?.onWallpaperScaleChanged(scale, animating)

        fun stopTransition() {
            stream?.stopTransition()
            if (stream?.supported != true) wallpaper?.clear()
        }

        fun followTransition() {
            stream?.followTransition()
            if (stream?.supported != true) wallpaper?.update(rect)
        }

        fun wallpaperMoved(wallpaperChanged: Boolean = false) {
            if (wallpaperChanged) {
                stream?.refreshWallpaper()
                stream?.retryIfTransientFailure()
                updateBackdrop()
            }
            if (stream?.supported != true) wallpaper?.dirty(wallpaperChanged)
        }

        fun clearBackdrop() {
            stream?.close()
            wallpaper?.clear()
        }

        private fun streamChanged() {
            if (stream?.supported == true) wallpaper?.clear()
            else wallpaper?.update(rect)
            backdropChanged()
        }

        private fun backdropChanged() {
            val hasSnapshot = wallpaper?.hasTexture == true && lens != null
            if (!hasSnapshot) lens?.clearBackdrop()
            blur?.setVisible(stream?.supported != true && !hasSnapshot, false)
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val host = view.get() ?: return
            if (rect.isEmpty || level() <= 0) return
            if (stream?.ownsPlate != true) {
                val alpha = syncContentAlpha()
                if (alpha <= 0.001f) return
                val night = dark()
                val saved = if (alpha < 0.999f) canvas.saveLayerAlpha(
                    rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat(),
                    (alpha * 255f).roundToInt(),
                ) else null
                try {
                    // 履歴画面から戻るときは屈折の描画が始まるまで透明なガラス面を描く。
                    if (stream?.supported != true && canvas.isHardwareAccelerated && !drawLens(canvas, host, night)) {
                        blur?.draw(canvas)
                    }
                    material.draw(
                        canvas, rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat(),
                        corner, corner, strength, night,
                    )
                } finally {
                    if (saved != null) canvas.restoreToCount(saved)
                }
            }
            if (!reported) {
                reported = true
                HookEntry.log("GLASS_HOME_DOCK_BOUNDS ${rect.width()}x${rect.height()} radius=$corner")
                onDrawn()
            }
        }

        private fun drawLens(canvas: Canvas, host: View, night: Boolean): Boolean {
            val optical = lens ?: return false
            val backdrop = wallpaper?.shaderFor(host) ?: return false
            try {
                optical.draw(
                    canvas, backdrop, rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(),
                    rect.bottom.toFloat(), corner, strength, night,
                    opacity = (strength / 45f).coerceAtMost(1f), tintFactor = material.tintFactor, dock = true,
                )
            } catch (error: RuntimeException) {
                lens = null
                wallpaper.clear()
                HookEntry.log("GLASS_HOME_DOCK_LENS_UNAVAILABLE ${error.javaClass.simpleName}")
                return false
            }
            if (!lensReported) {
                lensReported = true
                HookEntry.log("GLASS_HOME_DOCK_LENS_DRAWN")
            }
            return true
        }

        fun close() {
            clearBackdrop()
            blur?.setVisible(false, false)
            blur?.callback = null
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Required by Drawable")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        override fun invalidateDrawable(who: Drawable) = invalidateSelf()
        override fun scheduleDrawable(who: Drawable, what: Runnable, time: Long) = scheduleSelf(what, time)
        override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)
    }

    private class NativeBlur {
        private val root = View::class.java.getMethod("getViewRootImpl")
        private val create = root.returnType.getMethod("createBackgroundBlurDrawable")
        private val radius = create.returnType.getMethod("setBlurRadius", Int::class.javaPrimitiveType)
        private val corners = create.returnType.getMethod("setCornerRadius", Float::class.javaPrimitiveType)

        fun create(view: View): Drawable? = root.invoke(view)?.let { create.invoke(it) as? Drawable }

        fun configure(drawable: Drawable, blur: Int, corner: Float) {
            radius.invoke(drawable, blur)
            corners.invoke(drawable, corner)
        }
    }
}
