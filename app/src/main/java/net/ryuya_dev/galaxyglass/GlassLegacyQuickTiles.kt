package net.ryuya_dev.galaxyglass

import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.view.View
import android.view.WindowManager
import androidx.annotation.RequiresApi
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.roundToInt

internal fun isLegacyQuickActive(retired: Boolean, level: Int): Boolean = !retired && level > 0

internal fun resolveLegacyQuickProfile(className: String): GlassMaterial.Profile = when {
    className.endsWith("LargeTileView") -> GlassMaterial.Profile.QUICK_CONTROL
    "Brightness" in className || "Volume" in className -> GlassMaterial.Profile.QUICK_SLIDER
    else -> GlassMaterial.Profile.QUICK_GROUP
}

internal fun resolveLegacyQuickRadius(outline: Float, fallback: Float, width: Int, height: Int): Float {
    val radius = if (outline.isFinite() && outline > 0f) outline else fallback
    return radius.coerceIn(0f, minOf(width, height).coerceAtLeast(0) / 2f)
}

internal class LegacyQuickMethods(type: Class<*>) {
    val add = try {
        type.getMethod("addBarBackground", View::class.java, Boolean::class.javaPrimitiveType)
    } catch (_: NoSuchMethodException) {
        type.getMethod("addToBarBackground", View::class.java, Boolean::class.javaPrimitiveType)
    }
    val update = type.getMethod("setBackGroundDrawable", View::class.java, Int::class.javaPrimitiveType)
    val remove = runCatching { type.getMethod("removeFromBarBackground", View::class.java) }.getOrNull()
}

/** 背景が既に差し替えられていても、旧プレートへの参照だけは解除する。 */
internal fun releasePlateCallback(stock: Drawable, plate: Drawable.Callback) {
    if (stock.callback === plate) stock.callback = null
}

/** Compose 移行前のクイック設定で、SystemUI が登録したバーの背景だけを装飾する。 */
@RequiresApi(33)
internal class GlassLegacyQuickTiles(
    loader: ClassLoader,
    private val level: () -> Int,
    private val dark: () -> Boolean,
    private val unlocked: () -> Boolean,
    private val pointer: () -> GlassPointer?,
    private val material: GlassMaterial,
    private val panelBackdrop: () -> GlassPanelBackdrop?,
    private val onDrawn: () -> Unit,
) {
    private val handles = mutableListOf<ModernHook.Handle>()
    private val plates = WeakHashMap<View, QuickPlate>()
    private var reported = false
    private var retired = false

    init {
        val type = DexSymbols.findClass("com.android.systemui.qs.bar.ColoredBGHelper", false, loader)
        val methods = LegacyQuickMethods(type)
        try {
            hook(methods.add, ::wrap)
            hook(methods.update, ::wrap)
            methods.remove?.let { hook(it, ::restore) }
        } catch (error: Throwable) {
            close()
            throw error
        }

        // 再接続時には既にバーが登録済みの場合がある。取得できなくても以降の登録は監視する。
        runCatching {
            val dependency = DexSymbols.findClass("com.android.systemui.Dependency", false, loader)
            val instance = checkNotNull(dependency.getField("sDependency").get(null))
            val helper = dependency.getMethod("getDependencyInner", Any::class.java).invoke(instance, type)
            val views = (type.getField("barBGList").get(helper) as List<*>).toList()
            views.filterIsInstance<View>().forEach { updateView(it, ::wrap) }
        }.onFailure { HookEntry.log("GLASS_LEGACY_QUICK_INITIAL_UNAVAILABLE ${it.javaClass.simpleName}") }
    }

    private fun hook(method: Method, action: (View) -> Unit) {
        ModernHook.deoptimize(method)
        handles += ModernHook.aroundMethod(method) { chain ->
            val result = chain.proceed()
            if (retired) return@aroundMethod result
            val view = chain.getArg(0) as? View ?: return@aroundMethod result
            updateView(view, action)
            result
        }
    }

    private fun updateView(view: View, action: (View) -> Unit) {
        runCatching { action(view) }.onFailure {
            HookEntry.log("GLASS_LEGACY_QUICK_UPDATE_FAILED ${it.javaClass.simpleName}")
        }
    }

    private fun wrap(view: View) {
        if (retired) return
        val stock = view.background ?: return restore(view)
        // 登録処理の中からも背景更新が呼ばれるため、同じ背景を二重に包まない。
        if (stock is QuickPlate) return
        restore(view)
        val plate = QuickPlate(view, stock)
        plates[view] = plate
        view.background = plate
        stock.callback = plate
    }

    private fun restore(view: View) {
        val plate = plates.remove(view) ?: return
        releasePlateCallback(plate.stock, plate)
        if (view.background === plate) view.background = plate.stock
    }

    fun refresh() {
        if (retired) return
        if (level() <= 0) reported = false
        for ((view, plate) in plates.snapshotPairs()) {
            if (view.background === plate) view.postInvalidateOnAnimation()
        }
    }

    fun close() {
        retired = true
        for (handle in handles.asReversed()) {
            runCatching { handle.unhook() }.onFailure {
                HookEntry.log("GLASS_LEGACY_QUICK_UNHOOK_FAILED ${it.javaClass.simpleName}")
            }
        }
        handles.clear()
        plates.snapshotKeys().forEach { updateView(it, ::restore) }
    }

    private inner class QuickPlate(view: View, val stock: Drawable) : DrawableWrapper(stock) {
        val active: Boolean get() = isLegacyQuickActive(retired, level())
        private val host = WeakReference(view)
        private val profile = resolveLegacyQuickProfile(view.javaClass.simpleName)
        private val density = view.resources.displayMetrics.density
        private val fallbackRadius = runCatching {
            val id = view.resources.getIdentifier("panel_bar_corner_radius", "dimen", GlassTargets.SYSTEM_UI)
            if (id != 0) view.resources.getDimension(id) else 26f * density
        }.getOrDefault(26f * density)
        private val outline = Outline()
        private val radii = FloatArray(8)
        private val location = IntArray(2)
        private var drawFailed = false

        @Deprecated("背景の透過を描画側に伝えるために必要")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun draw(canvas: Canvas) {
            val view = host.get()
            val strength = level()
            val window = view?.rootView?.layoutParams as? WindowManager.LayoutParams
            if (!isLegacyQuickActive(retired, strength) || view == null || drawFailed || !unlocked() ||
                !canvas.isHardwareAccelerated || bounds.isEmpty || view.display?.displayId != 0 || window == null ||
                window.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
                super.draw(canvas)
                return
            }
            try {
                drawGlass(canvas, view, strength)
                if (!reported) {
                    reported = true
                    HookEntry.log("GLASS_LEGACY_QUICK_DRAWN")
                    onDrawn()
                }
            } catch (error: Exception) {
                drawFailed = true
                HookEntry.log("GLASS_LEGACY_QUICK_DRAW_FAILED ${error.javaClass.simpleName}")
                super.draw(canvas)
            }
        }

        private fun drawGlass(canvas: Canvas, view: View, strength: Int) {
            val rect = bounds
            val left = rect.left.toFloat()
            val top = rect.top.toFloat()
            val right = rect.right.toFloat()
            val bottom = rect.bottom.toFloat()
            val radius = runCatching {
                outline.setEmpty()
                stock.getOutline(outline)
                outline.radius
            }.getOrDefault(0f)
            radii.fill(resolveLegacyQuickRadius(radius, fallbackRadius, rect.width(), rect.height()))

            // 元の色やリップルの状態を変えず、合成時だけ背景を薄くする。
            val opacity = (255f * (1f - 0.0042f * strength)).roundToInt().coerceIn(0, 255)
            val save = canvas.saveLayerAlpha(left, top, right, bottom, opacity)
            try {
                super.draw(canvas)
            } finally {
                canvas.restoreToCount(save)
            }

            val night = dark()
            val backdrop = panelBackdrop()?.takeIf { it.isDrawReadyFor(view) }
            val touch = pointer()
            if (backdrop != null || touch != null) view.getLocationOnScreen(location)
            val refracted = backdrop?.draw(canvas, location[0].toFloat(), location[1].toFloat(),
                left, top, right, bottom, radii, strength, night, material.tintFactor, opacity = strength * 0.01f) == true
            val light = touch?.onSurface(location[0] + left, location[1] + top, right - left, bottom - top, density)
            material.drawSurface(canvas, left, top, right, bottom, radii, strength, night,
                fill = !refracted, rim = true, glint = light, profile = profile)
        }
    }

    companion object {
        // 設定を無効にしてもラッパーは残るため、現在の描画強度も確認する。
        internal fun ownsActiveBackground(view: View): Boolean = (view.background as? QuickPlate)?.active == true
    }
}
