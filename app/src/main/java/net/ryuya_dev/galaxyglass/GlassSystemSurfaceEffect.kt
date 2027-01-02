package net.ryuya_dev.galaxyglass

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.VectorDrawable
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import androidx.annotation.RequiresApi
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** 背景の境界が現在のビュー全体に一致するかを判定する。 */
internal fun isBackgroundBoundsSynced(
    left: Int, top: Int, right: Int, bottom: Int, viewWidth: Int, viewHeight: Int,
): Boolean = left == 0 && top == 0 && right == viewWidth && bottom == viewHeight

internal fun isBackgroundBoundsSynced(bounds: Rect, viewWidth: Int, viewHeight: Int): Boolean =
    isBackgroundBoundsSynced(bounds.left, bounds.top, bounds.right, bounds.bottom, viewWidth, viewHeight)

/** レイアウト直後は前回の境界が残るため、背景の描画後に限り独自の部分矩形も認める。 */
internal fun shouldTrustBackgroundOutlineBounds(
    left: Int, top: Int, right: Int, bottom: Int, viewWidth: Int, viewHeight: Int, duringDraw: Boolean,
): Boolean = if (duringDraw) {
    left < right && top < bottom
} else {
    isBackgroundBoundsSynced(left, top, right, bottom, viewWidth, viewHeight)
}

internal fun shouldTrustBackgroundOutlineBounds(
    stockBounds: Rect, viewWidth: Int, viewHeight: Int, duringDraw: Boolean,
): Boolean = shouldTrustBackgroundOutlineBounds(
    stockBounds.left, stockBounds.top, stockBounds.right, stockBounds.bottom, viewWidth, viewHeight, duringDraw,
)

/** 輪郭から角丸が取れない場合は、個別指定を優先して背景の角丸を復元する。 */
internal fun resolveGradientRadii(corners: FloatArray?, cornerRadius: Float, radii: FloatArray): Boolean {
    when {
        corners != null && corners.size >= radii.size -> corners.copyInto(radii, endIndex = radii.size)
        cornerRadius > 0f -> radii.fill(cornerRadius)
        else -> return false
    }
    return true
}

/** SystemUI が着色やキャストを行う Drawable を維持したまま標準プレートを調整する。 */
@RequiresApi(33)
internal class GlassSystemSurfaceEffect(
    private val material: GlassMaterial,
    private val powerActionIcon: Boolean,
    private val pipButton: Boolean = false,
    quickBar: View? = null,
    val pill: QuickPill? = null,
    private val onDrawn: () -> Unit = {},
) {
    private val quickBar = quickBar?.let(::WeakReference)
    private val outline = Outline()
    private val shape = Rect()
    private val trackBounds = if (pill == QuickPill.BRIGHTNESS) Rect() else null
    private val actionCircle by lazy { RectF() }
    private val screenToLocal by lazy { Matrix() }
    private val radii = FloatArray(8)
    private val layer = Plate()
    private val stockAlpha = StockFillAlpha()
    private var placement: Placement? = null
    private val isRegularOverlay: Boolean
        get() = placement == Placement.OVERLAY && pill == null && !powerActionIcon && !pipButton
    private var hostView: WeakReference<View>? = null
    private var resolvedStock: WeakReference<Drawable>? = null
    private val resolvedStockBounds = Rect()
    private var resolvedViewWidth = 0
    private var resolvedViewHeight = 0
    private var lastFallbackDp = 0
    private var needsDrawSync = false
    private var nativeOutline = false
    private var appliedTint = material.tint
    private var pipPressed = false
    private var pressAnimator: ValueAnimator? = null
    private val pressMatrix by lazy { Matrix() }
    private var ownsPressMatrix = false

    private enum class Placement { BACKGROUND, OVERLAY }

    private companion object {
        val PRESS_INTERPOLATOR by lazy { DecelerateInterpolator() }
    }

    fun update(view: View, strength: Int, fallbackDp: Int, keepFill: Boolean = false,
        boundedPlate: Boolean = false): Boolean {
        if (strength <= 0 || view.width <= 0 || view.height <= 0 || !view.isShown) {
            restore(view)
            return false
        }
        if (placement == Placement.BACKGROUND && view.background !== layer) placement = null
        val stock = view.background?.takeUnless { it === layer }
        val density = view.resources.displayMetrics.density
        val fill = pill?.fill(view)
        val resolved = when {
            pill != null -> resolvePill(view, fill)
            powerActionIcon -> resolvePowerActionCircle(view, density)
            pipButton -> resolvePipButtonCircle(view, stock, density)
            else -> resolveShape(view, stock, density * fallbackDp)
        }
        if (!resolved) {
            restore(view)
            return false
        }
        val dark = view.resources.configuration.isNightModeActive
        val asBackground = pill == null && stock == null && !powerActionIcon && !pipButton && !keepFill
        val nextPlacement = if (asBackground) Placement.BACKGROUND else Placement.OVERLAY
        val appearanceChanged = placement != nextPlacement || layer.fill != (asBackground || pipButton) ||
            layer.strength != strength ||
            layer.dark != dark || appliedTint != material.tint || layer.bounds != shape ||
            !layer.radii.contentEquals(radii)
        appliedTint = material.tint
        layer.strength = strength
        layer.dark = dark
        layer.setBounds(shape)
        radii.copyInto(layer.radii)

        if (asBackground) {
            stockAlpha.restore()
            if (placement == Placement.OVERLAY) view.overlay.remove(layer)
            layer.fill = true
            if (view.background !== layer) setBackgroundPreservingPadding(view, layer)
            placement = Placement.BACKGROUND
        } else {
            layer.fill = pipButton
            if (placement == Placement.BACKGROUND) setBackgroundPreservingPadding(view, null)
            if (placement != Placement.OVERLAY) view.overlay.add(layer)
            placement = Placement.OVERLAY
            // 状態別の背景と波紋の不透明度は所有者に任せる。
            // 背後の情報量が多い場合も標準の塗りを残して前景のコントラストを保つ。
            if (pill != null) {
                stockAlpha.update(fill, strength, pill.reduction)
                if (appearanceChanged) (view.parent as? View)?.invalidate()
            } else if (!keepFill && !pipButton && (nativeOutline || boundedPlate) && (stock is GradientDrawable || stock is ColorDrawable ||
                (stock is InsetDrawable && stock.drawable is GradientDrawable))) {
                stockAlpha.update(stock, strength, .42f)
            } else stockAlpha.restore()
        }
        if (isRegularOverlay) {
            if (hostView?.get() !== view) hostView = WeakReference(view)
            lastFallbackDp = fallbackDp
            recordShapeSource(view, stock)
            needsDrawSync = stock != null && !isBackgroundBoundsSynced(resolvedStockBounds, view.width, view.height)
        } else if (hostView != null) {
            clearDrawSync()
        }
        if (appearanceChanged) layer.invalidateSelf()
        return true
    }

    private fun recordShapeSource(view: View, stock: Drawable?) {
        resolvedViewWidth = view.width
        resolvedViewHeight = view.height
        if (stock == null) {
            resolvedStock = null
            resolvedStockBounds.setEmpty()
        } else {
            if (resolvedStock?.get() !== stock) resolvedStock = WeakReference(stock)
            resolvedStockBounds.set(stock.bounds)
        }
    }

    private fun clearDrawSync() {
        hostView = null
        resolvedStock = null
        resolvedStockBounds.setEmpty()
        resolvedViewWidth = 0
        resolvedViewHeight = 0
        lastFallbackDp = 0
        needsDrawSync = false
    }

    /** ビューが背景を描いた後、仮の形状を使った場合や背景・サイズが変わった場合だけ輪郭を取り直す。 */
    private fun syncShapeForDraw(): Boolean {
        if (!isRegularOverlay) return true
        val host = hostView?.get() ?: return true
        if (host.width <= 0 || host.height <= 0 || !host.isShown) return false
        val stock = host.background?.takeUnless { it === layer }
        val boundsChanged = if (stock == null) !resolvedStockBounds.isEmpty else stock.bounds != resolvedStockBounds
        if (!needsDrawSync && resolvedStock?.get() === stock && !boundsChanged &&
            host.width == resolvedViewWidth && host.height == resolvedViewHeight) return true

        if (!resolveShape(host, stock, host.resources.displayMetrics.density * lastFallbackDp, duringDraw = true)) {
            needsDrawSync = true
            return false
        }
        layer.setBounds(shape)
        radii.copyInto(layer.radii)
        recordShapeSource(host, stock)
        needsDrawSync = false
        return true
    }

    fun pillChanged(view: View): Boolean {
        if (pill == null) return false
        val fill = pill.fill(view)
        return stockAlpha.changed(fill) || (trackBounds != null && pillBounds(view, fill, trackBounds) != shape)
    }

    private fun pillBounds(view: View, fill: Drawable?, out: Rect): Rect {
        if (pill == QuickPill.BRIGHTNESS && fill != null && !fill.bounds.isEmpty) {
            // トラックの座標は SeekBar のパディングを除いた領域が原点。
            out.set(fill.bounds)
            out.offset(view.paddingLeft, view.paddingTop)
            if (out.intersect(0, 0, view.width, view.height)) return out
        }
        out.set(0, 0, view.width, view.height)
        return out
    }

    private fun resolvePill(view: View, fill: Drawable?): Boolean {
        pillBounds(view, fill, shape)
        radii.fill(minOf(shape.width(), shape.height()) * .5f)
        return true
    }

    /** 子の描画直前に親の座標系で屈折と薄い色を描く。縁だけは子の上に残す。 */
    fun drawPill(view: View, canvas: Canvas, backdrop: GlassPanelBackdrop?): Boolean {
        val profile = pill?.profile ?: return false
        if (placement == null || !view.isShown || view.alpha <= 0f) return false
        val saved = canvas.save()
        try {
            canvas.translate(view.left.toFloat(), view.top.toFloat())
            if (!view.matrix.isIdentity) canvas.concat(view.matrix)
            val refracted = backdrop != null && drawRefraction(view, canvas, backdrop, .86f * view.alpha)
            material.drawSurface(canvas, shape.left.toFloat(), shape.top.toFloat(), shape.right.toFloat(),
                shape.bottom.toFloat(), radii, layer.strength, layer.dark, fill = true, rim = false,
                opacity = view.alpha, profile = profile)
            return refracted
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun resolvePipButtonCircle(view: View, stock: Drawable?, density: Float): Boolean {
        val transparent = stock == null || (stock is ColorDrawable && stock.alpha == 0)
        val samsungIcon = (view as? ImageButton)?.drawable as? VectorDrawable
        val samsungSize = (24f * density).roundToInt()
        // Samsung の上部操作ボタンは大きめのタッチ領域内に直径 24 dp の円を描く。
        if (transparent && samsungIcon != null && abs(samsungIcon.intrinsicWidth - samsungSize) <= 1 &&
            abs(samsungIcon.intrinsicHeight - samsungSize) <= 1 && !samsungIcon.bounds.isEmpty &&
            resolveArtworkBounds(view, samsungIcon)) {
            radii.fill(minOf(shape.width(), shape.height()) / 2f)
            return true
        }
        val size = minOf(view.width, view.height)
        // PiP2 はビューと同じ大きさの円をぼかすため、メニューのサイズ変更に追従する。
        val diameter = if (view.javaClass.name == "com.android.wm.shell.pip2.phone.PipMenuActionView") size
            else minOf(36f * density, size - 4f * density).roundToInt()
        if (diameter <= 0) return false
        val left = (view.width - diameter) / 2
        val top = (view.height - diameter) / 2
        shape.set(left, top, left + diameter, top + diameter)
        radii.fill(diameter / 2f)
        return true
    }

    @RequiresApi(33)
    fun drawBackdrop(view: View, canvas: Canvas, backdrop: GlassPanelBackdrop, opacity: Float): Boolean {
        if (placement == null) return false
        return drawRefraction(view, canvas, backdrop, opacity)
    }

    private fun drawRefraction(view: View, canvas: Canvas, backdrop: GlassPanelBackdrop, opacity: Float): Boolean {
        if (layer.strength <= 0 || !canvas.isHardwareAccelerated || !view.isShown ||
            !backdrop.isDrawReadyFor(view)) return false
        screenToLocal.reset()
        view.transformMatrixToLocal(screenToLocal)
        return backdrop.draw(canvas, 0f, 0f, shape.left.toFloat(), shape.top.toFloat(),
            shape.right.toFloat(), shape.bottom.toFloat(), radii, layer.strength, layer.dark,
            material.tintFactor, opacity * layer.strength / 100f, screenToLocal)
    }

    /** Samsung が onDraw 内で可視区間を移動させながら描くプレート。 */
    fun drawNotificationControls(view: View, canvas: Canvas, visible: Rect, stock: Drawable, strength: Int,
        backdrop: GlassPanelBackdrop?): Boolean {
        shape.set(visible)
        outline.setEmpty()
        stock.getOutline(outline)
        val radius = outline.radius.takeIf { it > 0f } ?: 24f * view.resources.displayMetrics.density
        radii.fill(radius.coerceAtMost(minOf(shape.width(), shape.height()) * 0.5f))
        layer.dark = view.resources.configuration.isNightModeActive
        layer.strength = strength
        val saved = canvas.save()
        try {
            canvas.clipRect(visible)
            val refracted = backdrop != null && drawRefraction(view, canvas, backdrop, 0.78f)
            material.drawSurface(canvas, shape.left.toFloat(), shape.top.toFloat(), shape.right.toFloat(),
                shape.bottom.toFloat(), radii, strength, layer.dark, fill = !refracted, rim = true,
                profile = GlassMaterial.Profile.SYSTEM_SURFACE)
            return refracted
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun resolvePowerActionCircle(view: View, density: Float): Boolean {
        val icon = view as? ImageView ?: return false
        val artwork = icon.drawable as? VectorDrawable ?: return false
        // BZI9 のアクション用ベクターは 64 単位の領域に直径 62 単位の円を描く。
        val nativeSize = (64f * density).roundToInt()
        if (abs(artwork.intrinsicWidth - nativeSize) > 1 ||
            abs(artwork.intrinsicHeight - nativeSize) > 1 || artwork.bounds.isEmpty) return false

        if (!resolveArtworkBounds(icon, artwork, 1f / 64f)) return false
        radii.fill(minOf(shape.width(), shape.height()) / 2f)
        return true
    }

    private fun resolveArtworkBounds(icon: ImageView, artwork: Drawable, inset: Float = 0f): Boolean {
        actionCircle.set(artwork.bounds)
        actionCircle.inset(actionCircle.width() * inset, actionCircle.height() * inset)
        if (!icon.imageMatrix.mapRect(actionCircle)) return false
        actionCircle.offset(icon.paddingLeft.toFloat(), icon.paddingTop.toFloat())
        shape.set(ceil(actionCircle.left).toInt(), ceil(actionCircle.top).toInt(),
            floor(actionCircle.right).toInt(), floor(actionCircle.bottom).toInt())
        return !shape.isEmpty && shape.containsIn(icon)
    }

    private fun Rect.containsIn(view: View): Boolean =
        left >= 0 && top >= 0 && right <= view.width && bottom <= view.height

    private fun resolveShape(view: View, stock: Drawable?, fallbackRadius: Float, duringDraw: Boolean = false): Boolean {
        nativeOutline = false
        if (stock is ColorDrawable && stock.color ushr 24 == 0 && fallbackRadius <= 0f) return false
        if (stock != null) {
            val trustBounds = shouldTrustBackgroundOutlineBounds(stock.bounds, view.width, view.height, duringDraw)
            outline.setEmpty()
            stock.getOutline(outline)
            if (outline.getRect(shape) && !shape.isEmpty && outline.radius > 0f) {
                // 背景のサイズが未更新でも角丸は活かし、境界だけはビュー全体で仮置きする。
                if (!trustBounds || !shape.containsIn(view)) shape.set(0, 0, view.width, view.height)
                radii.fill(outline.radius)
                nativeOutline = true
                return true
            }
            val gradient = when (stock) {
                is GradientDrawable -> stock
                is InsetDrawable -> stock.drawable as? GradientDrawable
                else -> null
            }
            if (gradient != null && resolveGradientRadii(gradient.cornerRadii, gradient.cornerRadius, radii)) {
                val bounds = gradient.bounds
                if (trustBounds && !bounds.isEmpty && bounds.containsIn(view)) shape.set(bounds)
                else shape.set(0, 0, view.width, view.height)
                nativeOutline = true
                return true
            }
            // 標準の円形ボタンに合わせて重ね、波紋の色は変更しない。
            if (stock is RippleDrawable && fallbackRadius <= 0f) return false
        }
        if (fallbackRadius <= 0f) return false
        shape.set(0, 0, view.width, view.height)
        radii.fill(fallbackRadius)
        return true
    }

    fun setPipHotspot(x: Float, y: Float) {
        val bounds = layer.bounds
        if (bounds.isEmpty) return
        layer.touchX = ((x - bounds.left) / bounds.width()).coerceIn(0f, 1f)
        layer.touchY = ((y - bounds.top) / bounds.height()).coerceIn(0f, 1f)
        if (pipPressed) layer.invalidateSelf()
    }

    fun setPipPressed(view: View, pressed: Boolean) {
        if (!pipButton || pipPressed == pressed || placement == null) return
        pipPressed = pressed
        pressAnimator?.cancel()
        pressAnimator = null
        val target = if (pressed) 1f else 0f
        if (!ValueAnimator.areAnimatorsEnabled()) {
            updatePipPress(view, target, animate = false)
            return
        }
        // 同一フレーム内で終わる短いタップにも解放時の動きを付ける。
        if (pressed) updatePipPress(view, maxOf(layer.press, .42f), animate = true)
        val button = WeakReference(view)
        pressAnimator = ValueAnimator.ofFloat(layer.press, target).apply {
            duration = if (pressed) 108L else 205L
            interpolator = PRESS_INTERPOLATOR
            addUpdateListener {
                button.get()?.let { view -> updatePipPress(view, it.animatedValue as Float, animate = true) }
            }
            start()
        }
    }

    private fun updatePipPress(view: View, amount: Float, animate: Boolean) {
        layer.press = amount
        layer.invalidateSelf()
        if (!animate || amount <= 0f) {
            clearPipScale(view)
            return
        }
        // 記号と標準背景を含めた操作部全体を拡大縮小する。
        // RenderNode のアニメーション行列はビューの入力座標変換から独立している。
        val current = view.animationMatrix
        if (ownsPressMatrix && current != pressMatrix) ownsPressMatrix = false
        if ((current != null && !ownsPressMatrix) || view.animation?.hasEnded() == false) return
        val scale = 1f + amount * .14f
        pressMatrix.setScale(scale, scale, layer.bounds.exactCenterX(), layer.bounds.exactCenterY())
        view.animationMatrix = pressMatrix
        ownsPressMatrix = true
    }

    private fun clearPipScale(view: View) {
        if (!ownsPressMatrix) return
        if (view.animationMatrix == pressMatrix) view.animationMatrix = null
        ownsPressMatrix = false
    }

    fun restore(view: View) {
        pressAnimator?.cancel()
        pressAnimator = null
        pipPressed = false
        layer.press = 0f
        layer.touchX = .5f
        layer.touchY = .5f
        clearPipScale(view)
        if (placement == Placement.OVERLAY) view.overlay.remove(layer)
        if (placement == Placement.BACKGROUND && view.background === layer) setBackgroundPreservingPadding(view, null)
        placement = null
        clearDrawSync()
        stockAlpha.restore()
        if (pill != null) (view.parent as? View)?.invalidate()
    }

    private fun setBackgroundPreservingPadding(view: View, drawable: Drawable?) {
        val start = view.paddingStart
        val top = view.paddingTop
        val end = view.paddingEnd
        val bottom = view.paddingBottom
        view.background = drawable
        if (view.paddingStart != start || view.paddingTop != top || view.paddingEnd != end || view.paddingBottom != bottom) {
            view.setPaddingRelative(start, top, end, bottom)
        }
    }

    private inner class Plate : Drawable() {
        val radii = FloatArray(8)
        var dark = false
        var strength = 0
        var fill = false
        var press = 0f
        var touchX = .5f
        var touchY = .5f
        private var reported = false
        private val pressLight by lazy { GlassPipPressLight() }

        override fun draw(canvas: Canvas) {
            // 描画直前に背景が差し替わった場合も、旧プレートの縁を重ねない。
            if (placement == null || quickBar?.get()?.let { GlassLegacyQuickTiles.ownsActiveBackground(it) } == true) return
            if (!syncShapeForDraw()) return
            material.drawSurface(canvas, bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(),
                bounds.bottom.toFloat(), radii, strength, dark, fill = fill, rim = true,
                profile = when {
                    pill != null -> pill.profile
                    pipButton -> GlassMaterial.Profile.PIP_CONTROL
                    powerActionIcon -> GlassMaterial.Profile.POWER_ACTION
                    else -> GlassMaterial.Profile.SYSTEM_SURFACE
                })
            if (pipButton && press > 0f && !bounds.isEmpty) {
                pressLight.draw(canvas, bounds, touchX, touchY, press, dark)
            }
            if (!reported && !bounds.isEmpty && strength > 0) {
                reported = true
                onDrawn()
            }
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Required by Drawable")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
