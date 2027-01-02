package net.ryuya_dev.galaxyglass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.core.view.OneShotPreDrawListener
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun findBlurCropMethod(blurType: Class<*>): Method? {
    val methods = blurType.declaredMethods.filter { it.returnType == Void.TYPE }
    fun unique(vararg parameters: Class<*>) =
        methods.singleOrNull { it.parameterTypes.contentEquals(parameters) }

    return unique(Rect::class.java, Bitmap::class.java)
        ?: unique(Integer.TYPE, Bitmap::class.java, Rect::class.java)
}

/** フォルダの開閉時に切り替わる背景を装飾する。 */
@RequiresApi(33)
internal class GlassFolderBackdrop(
    private val loader: ClassLoader,
    private val level: () -> Int,
    private val dark: () -> Boolean,
    private val material: GlassMaterial,
    private val onDrawn: () -> Unit,
) {
    private enum class Role { POPUP, FULL, OPENING, CLOSING }

    private class Motion(moving: View, settled: View?, val closedCorner: Float, opening: Boolean) {
        val moving = WeakReference(moving)
        val settled = WeakReference(settled)
        var openFraction = if (opening) 0f else 1f
    }

    private fun folderType(vararg names: String): Class<*> {
        val root = "com.honeyspace.ui.honeypots.folder.presentation"
        var lastError: ClassNotFoundException? = null
        for (name in names) {
            for (candidate in listOf("$root.open.$name", "$root.$name")) {
                try {
                    return DexSymbols.findClass(candidate, false, loader)
                } catch (error: ClassNotFoundException) {
                    lastError = error
                }
            }
        }
        throw requireNotNull(lastError)
    }

    private val popup = folderType("OpenPopupFolderContainer")
    private val full = folderType("OpenFullFolderContainer")
    private val stroke = runCatching { folderType("StrokeBackground") }.getOrNull()
    private val blur = folderType("BlurBackground", "OpenFolderBlurBackground")
    private val popupRadius = runCatching { stroke?.getDeclaredMethod("getRadius") }.getOrNull()
    private val fullTray = full.getMethod("getOpenFolderFRView")
    private val blurInfo = View::class.java.getDeclaredField("mBlurInfo").apply { isAccessible = true }
    private val getMode = blurInfo.type.getMethod("getBlurMode")
    private val getBitmap = blurInfo.type.getMethod("getCapturedBitmap")
    private val surfaces = WeakHashMap<View, Plate>()
    private val attachments = WeakHashMap<View, View.OnAttachStateChangeListener>()
    private val active = WeakHashMap<Any, Motion>()
    private val motionByView = WeakHashMap<View, Motion>()
    private val reported = mutableSetOf<Role>()
    private var reportedHandoff = false

    init {
        val steadyHooks = mutableListOf<ModernHook.Handle>()
        try {
            steadyHooks += ModernHook.hookAllConstructors(stroke ?: popup, object : ModernHook.Callback() {
                override fun afterHookedMethod(param: ModernHook.Param) {
                    if (!param.hasThrowable()) safely("popup") {
                        val view = param.thisObject as View
                        if (stroke != null) watchStroke(view) else watchPopupContainer(view)
                    }
                }
            })
            findBlurCropMethod(blur)?.let { applyCrop ->
                steadyHooks += ModernHook.aroundMethod(applyCrop) { chain ->
                    val result = chain.proceed()
                    val parent = (chain.thisObject as View).parent as? ViewGroup ?: return@aroundMethod result
                    if (stroke != null) {
                        child(parent, stroke)?.let { surfaces[it]?.invalidateSelf() }
                    } else if (popup.isInstance(parent)) safely("popup") {
                        stylePopupContainer(parent)
                        surfaces[parent]?.invalidateSelf()
                    }
                    result
                }
            }
            steadyHooks += ModernHook.hookAllConstructors(full, object : ModernHook.Callback() {
                override fun afterHookedMethod(param: ModernHook.Param) {
                    if (!param.hasThrowable()) safely("full") { watchFullFolder(param.thisObject as View) }
                }
            })
        } catch (error: Throwable) {
            steadyHooks.asReversed().forEach { it.unhook() }
            throw error
        }
        // BZI9 固有の補助フックが使えなくても、通常の背景監視は維持する。
        if (DexSymbols.isReviewedStock(loader)) {
            for (callback in listOf("b", "f")) safely("full_binding") {
                val method = full.getDeclaredMethod(callback, Boolean::class.javaPrimitiveType)
                ModernHook.aroundMethod(method) { chain ->
                    val result = chain.proceed()
                    safely("full") { styleFullFolder(chain.thisObject) }
                    result
                }
            }
            safely("full_binding") {
                val binding = DexSymbols.findClass("gb.t", false, loader)
                val bind = binding.getDeclaredMethod("executeBindings")
                val root = binding.getMethod("getRoot")
                ModernHook.deoptimize(bind)
                ModernHook.aroundMethod(bind) { chain ->
                    val result = chain.proceed()
                    if (level() > 0) safely("full") {
                        val folder = root.invoke(chain.thisObject)
                        if (full.isInstance(folder)) styleFullFolder(requireNotNull(folder))
                    }
                    result
                }
            }
            safely("transition") { hookTransition(loader) }
        }
    }

    fun find(view: View) = safely("attach") {
        when {
            popup.isInstance(view) && view is ViewGroup -> {
                if (stroke != null) child(view, stroke)?.let(::watchStroke) else watchPopupContainer(view)
            }
            full.isInstance(view) -> watchFullFolder(view)
        }
    }

    fun idleForHotReload() = active.isEmpty()

    fun close() {
        for ((view, listener) in attachments.snapshotPairs()) {
            view.removeOnAttachStateChangeListener(listener)
            if (listener is FolderWatch) listener.cancelPreDraw()
        }
        attachments.clear()
        for ((view, plate) in surfaces.snapshotPairs()) {
            plate.clearCrop()
            if (view.background === plate) view.background = plate.original
            if (view is ImageView && view.drawable === plate) view.setImageDrawable(plate.original)
        }
        surfaces.clear()
        motionByView.clear()
    }

    fun refresh() {
        surfaces.snapshotValues().forEach {
            if (level() <= 0) it.clearCrop()
            it.invalidateSelf()
        }
        if (level() <= 0) return
        for (view in attachments.snapshotKeys()) {
            if (!view.isAttachedToWindow) continue
            when {
                stroke?.isInstance(view) == true -> safely("popup") { styleStroke(view) }
                stroke == null && popup.isInstance(view) -> safely("popup") { stylePopupContainer(view) }
                full.isInstance(view) -> safely("full") { styleFullFolder(view) }
            }
        }
    }

    private fun hookTransition(loader: ClassLoader) {
        val folderTray = folderType("OpenFolderFRView")
        val animator = DexSymbols.findClass("lb.e0", false, loader)
        val prepare = animator.getDeclaredMethod("A",
            Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        val transform = animator.getDeclaredMethod(
            "c0", View::class.java, Boolean::class.javaPrimitiveType, Float::class.javaPrimitiveType,
            Point::class.java, PointF::class.java,
        )
        val cleanup = animator.getDeclaredMethod("t")
        // BZI9 のアニメーターは背景画像と複製したアプリアイコンを別のフィールドに保持する。
        val image = animator.getDeclaredField("i").apply { isAccessible = true }
        val target = animator.getDeclaredField("e").apply { isAccessible = true }
        val info = animator.getDeclaredField("d").apply { isAccessible = true }
        val radius = info.type.getDeclaredField("e").apply { isAccessible = true }
        val icon = info.type.getDeclaredField("a").apply { isAccessible = true }
        check(ImageView::class.java.isAssignableFrom(image.type) && radius.type == Int::class.javaPrimitiveType)
        ModernHook.deoptimize(prepare)
        val handles = mutableListOf<ModernHook.Handle>()
        try {
            handles += ModernHook.aroundMethod(prepare) { chain ->
                val result = chain.proceed()
                if (level() > 0) safely("transition") {
                    val owner = chain.thisObject
                    val view = image.get(owner) as? ImageView ?: return@safely
                    val stock = view.drawable
                    if (stock is Plate) return@safely
                    val nativeInfo = info.get(owner)
                    val originalIcon = icon.get(nativeInfo) as? View
                    val nativeRadius = radius.getInt(nativeInfo).toFloat()
                    val opening = chain.getArg(1) as Boolean
                    val settled = (target.get(owner) as? View)?.let { backgroundHost(it, folderTray) }
                    val iconCorner = originalIcon?.let { minOf(it.width, it.height) * 0.26f } ?: 0f
                    endMotion(owner)
                    val motion = Motion(view, settled, iconCorner, opening)
                    active[owner] = motion
                    motionByView[view] = motion
                    if (settled != null) motionByView[settled] = motion
                    val plate = Plate(view, stock, nativeRadius, if (opening) Role.OPENING else Role.CLOSING)
                    surfaces[view] = plate
                    view.setImageDrawable(plate)
                    stock?.callback = plate
                    settled?.let { surfaces[it]?.invalidateSelf() }
                }
                result
            }
            ModernHook.deoptimize(transform)
            handles += ModernHook.aroundMethod(transform) { chain ->
                val result = chain.proceed()
                val motion = active[chain.thisObject] ?: return@aroundMethod result
                if (chain.getArg(0) !== motion.moving.get()) return@aroundMethod result
                val fraction = (chain.getArg(2) as Float).coerceIn(0f, 1f)
                val openFraction = if (chain.getArg(1) == true) fraction else 1f - fraction
                if (abs(motion.openFraction - openFraction) >= 0.001f) {
                    motion.openFraction = openFraction
                    invalidateMotion(motion)
                }
                result
            }
            handles += ModernHook.aroundMethod(cleanup) { chain ->
                val result = chain.proceed()
                endMotion(chain.thisObject)
                result
            }
        } catch (error: Throwable) {
            handles.asReversed().forEach { it.unhook() }
            throw error
        }
    }

    private fun backgroundHost(target: View, folderTray: Class<*>): View? = when {
        popup.isInstance(target) && target is ViewGroup -> if (stroke != null) child(target, stroke) else target
        folderTray.isInstance(target) && full.isInstance(target.parent) -> target
        else -> null
    }

    private fun invalidateMotion(motion: Motion) {
        motion.moving.get()?.let { surfaces[it]?.invalidateSelf() }
        motion.settled.get()?.let { surfaces[it]?.invalidateSelf() }
    }

    private fun endMotion(owner: Any) {
        val motion = active.remove(owner) ?: return
        motion.moving.get()?.let { motionByView.remove(it, motion) }
        motion.settled.get()?.let { motionByView.remove(it, motion) }
        invalidateMotion(motion)
    }

    private fun watchStroke(view: View) {
        if (view in surfaces) return
        val plate = Plate(view, null, 0f, Role.POPUP)
        surfaces[view] = plate
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = safely("popup") { styleStroke(view) }
            override fun onViewDetachedFromWindow(view: View) = plate.clearCrop()
        }
        attachments[view] = listener
        view.addOnAttachStateChangeListener(listener)
        if (view.isAttachedToWindow) styleStroke(view)
    }

    private fun styleStroke(view: View) {
        val parent = view.parent as? ViewGroup ?: return
        if (!popup.isInstance(parent) || level() <= 0) return
        val plate = surfaces[view] ?: return
        plate.corner = resolvePopupCorner(view)
        plate.blurView = WeakReference(child(parent, blur))
        if (view.background !== plate) {
            plate.original = view.background
            view.background = plate
            plate.drawable?.callback = plate
        }
    }

    private fun resolvePopupCorner(view: View): Float {
        val radius = runCatching { popupRadius?.invoke(view) as? Float }.getOrNull()
        if (radius != null && radius.isFinite() && radius > 0f) return radius
        val outlineRadius = outlineCorner(view, Outline())
        return if (outlineRadius > 0f) outlineRadius else folderCorner(view)
    }

    private fun outlineCorner(view: View, outline: Outline): Float {
        if (view.width <= 0 || view.height <= 0) return 0f
        val provider = view.outlineProvider ?: return 0f
        return try {
            outline.setEmpty()
            provider.getOutline(view, outline)
            val radius = outline.radius
            if (radius.isFinite() && radius > 0f) radius else 0f
        } catch (_: Exception) {
            0f
        }
    }

    private fun folderCorner(view: View, popupContainer: Boolean = false): Float {
        val resources = view.resources
        fun dimension(name: String): Float? {
            val id = resources.getIdentifier(name, "dimen", view.context.packageName)
            return if (id != 0) resources.getDimension(id) else null
        }
        if (popupContainer) dimension("folder_bg_radius_popup")?.let { return it }
        return dimension("folder_bg_radius") ?: 24f * resources.displayMetrics.density
    }

    private fun watchPopupContainer(view: View) = watchFolder(view, "popup", ::stylePopupContainer)

    // One UI 8.0 では色やブラーの子ビューが非表示または半透明になるため、親の背景を使う。
    private fun stylePopupContainer(view: View) {
        if (level() <= 0 || view !is ViewGroup) return
        val blurView = child(view, blur)
        val corner = popupOutlineCorner(view, blurView, Outline()).takeIf { it > 0f }
            ?: folderCorner(view, popupContainer = true)
        val stock = view.background
        val plate = if (stock is Plate) {
            stock.corner = corner
            stock
        } else {
            surfaces[view]?.clearCrop()
            val next = Plate(view, stock, corner, Role.POPUP, keepStock = true)
            surfaces[view] = next
            view.background = next
            stock?.callback = next
            next
        }
        plate.blurView = WeakReference(blurView)
    }

    private fun popupOutlineCorner(view: View, blurView: View?, outline: Outline): Float {
        val radius = if (blurView != null) outlineCorner(blurView, outline) else 0f
        return if (radius > 0f) radius else outlineCorner(view, outline)
    }

    private fun watchFullFolder(view: View) = watchFolder(view, "full", ::styleFullFolder)

    private fun watchFolder(view: View, surface: String, style: (View) -> Unit) {
        if (view in attachments) return
        val listener = FolderWatch(surface, style)
        attachments[view] = listener
        view.addOnAttachStateChangeListener(listener)
        if (view.isAttachedToWindow) listener.onViewAttachedToWindow(view)
    }

    private inner class FolderWatch(
        private val surface: String,
        private val style: (View) -> Unit,
    ) : View.OnAttachStateChangeListener {
        private var preDraw: OneShotPreDrawListener? = null

        override fun onViewAttachedToWindow(view: View) {
            cancelPreDraw()
            safely(surface) { style(view) }
            // 接続後にホームが背景を設定し直す場合に備え、初回描画の直前にも確認する。
            preDraw = OneShotPreDrawListener.add(view) {
                preDraw = null
                if (attachments[view] === this && view.isAttachedToWindow) {
                    safely(surface) { style(view) }
                }
            }
        }

        override fun onViewDetachedFromWindow(view: View) {
            cancelPreDraw()
            surfaces[view]?.clearCrop()
        }

        fun cancelPreDraw() {
            preDraw?.removeListener()
            preDraw = null
        }
    }

    private fun styleFullFolder(folder: Any) {
        if (level() <= 0) return
        val tray = fullTray.invoke(folder) as? View ?: return
        val stock = tray.background
        if (stock is Plate) return
        val plate = Plate(tray, stock, folderCorner(tray), Role.FULL)
        surfaces[tray] = plate
        tray.background = plate
        stock?.callback = plate
    }

    private fun child(parent: ViewGroup, type: Class<*>): View? {
        for (index in 0 until parent.childCount) {
            val view = parent.getChildAt(index)
            if (type.isInstance(view)) return view
        }
        return null
    }

    private fun safely(surface: String, action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            HookEntry.log("GLASS_FOLDER_UNAVAILABLE $surface ${error.javaClass.simpleName}: ${error.message}")
        } catch (error: LinkageError) {
            HookEntry.log("GLASS_FOLDER_UNAVAILABLE $surface ${error.javaClass.simpleName}")
        }
    }

    private inner class Plate(
        view: View, stock: Drawable?, var corner: Float, private val role: Role,
        private val keepStock: Boolean = false,
    ) : DrawableWrapper(stock ?: ColorDrawable(Color.TRANSPARENT)) {
        // 描画用の透明な代替背景と、解除時に戻す元の背景を区別する。
        var original: Drawable? = stock
            set(value) {
                field = value
                setDrawable(value ?: ColorDrawable(Color.TRANSPARENT))
            }

        private val host = WeakReference(view)
        private val density = view.resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val matrix = Matrix()
        private var lens: GlassLens? = null
        private var source: BitmapShader? = null
        private var crop = WeakReference<Bitmap>(null)
        private val cropBounds = Rect()
        private val radii = FloatArray(8)
        private val popupOutline = if (role == Role.POPUP && popupRadius == null) Outline() else null
        private var drawFailed = false
        var blurView = WeakReference<View>(null)

        fun clearCrop() {
            crop.clear()
            source = null
            cropBounds.setEmpty()
        }

        @Deprecated("Required by Drawable")
        override fun getOpacity(): Int = if (level() > 0) PixelFormat.TRANSLUCENT else super.getOpacity()

        override fun draw(canvas: Canvas) {
            val view = host.get()
            val strength = level()
            if (view == null || view.display?.displayId != 0 || strength <= 0 ||
                !canvas.isHardwareAccelerated || bounds.isEmpty || drawFailed) {
                super.draw(canvas)
                return
            }
            try {
                drawGlass(canvas, view, strength)
                if (reported.add(role)) HookEntry.log("GLASS_FOLDER_SURFACE_DRAWN role=${role.name}")
                onDrawn()
            } catch (error: Exception) {
                drawFailed = true
                clearCrop()
                HookEntry.log("GLASS_FOLDER_DRAW_FAILED role=${role.name} ${error.javaClass.simpleName}")
                super.draw(canvas)
            }
        }

        private fun drawGlass(canvas: Canvas, view: View, strength: Int) {
            // One UI 8 では初回レイアウト後に確定する角丸を描画時にも反映する。
            if (popupOutline != null) {
                val latest = if (keepStock) popupOutlineCorner(view, blurView.get(), popupOutline)
                    else outlineCorner(view, popupOutline)
                if (latest > 0f) corner = latest
            }
            val rect = bounds
            val left = rect.left.toFloat()
            val top = rect.top.toFloat()
            val right = rect.right.toFloat()
            val bottom = rect.bottom.toFloat()
            val night = dark()
            val animated = role == Role.OPENING || role == Role.CLOSING
            val motion = motionByView[view]
            val settled = motion?.settled?.get()
            val fraction = motion?.openFraction ?: 1f
            // ジェスチャーやばねの進捗に両方の背景を合わせ、終了時の濃度の急変を防ぐ。
            val opacity = when {
                motion == null || settled == null -> 1f
                animated && !settled.isShown -> 1f
                animated -> 1f - fraction
                else -> fraction
            }
            if (opacity <= 0f) return
            val radius = if (animated && corner <= 0f) 0.24f * minOf(rect.width(), rect.height()) else corner
            val scaleX = abs(view.scaleX).coerceAtLeast(0.05f)
            val scaleY = abs(view.scaleY).coerceAtLeast(0.05f)
            val endCorner = settled?.let { surfaces[it]?.corner } ?: radius
            val xCorner: Float
            val yCorner: Float
            if (animated && motion != null && motion.closedCorner > 0f) {
                val screenCorner = motion.closedCorner + (endCorner - motion.closedCorner) * fraction
                xCorner = (screenCorner / scaleX).coerceIn(0f, rect.width() / 2f)
                yCorner = (screenCorner / scaleY).coerceIn(0f, rect.height() / 2f)
            } else {
                xCorner = radius
                yCorner = radius
            }

            if (role != Role.POPUP || keepStock) {
                // 大フォルダのプレビューを含む元の描画を残す。
                val stockOpacity = ((255 - strength * 0.92f) * opacity).roundToInt().coerceIn(0, 255)
                drawStock(canvas, stockOpacity)
            }
            val shader = if (role == Role.POPUP) cropShader().also { if (it == null) clearCrop() } else null
            if (shader != null) {
                val glass = lens ?: GlassLens(density).also { lens = it }
                glass.draw(canvas, shader, left, top, right, bottom, radius, strength, night,
                    opacity = strength * 0.0078f * opacity, tintFactor = material.tintFactor)
            }
            paint.color = if (night) 0xff27394e.toInt() else 0xffbacde3.toInt()
            paint.alpha = (strength * 0.5f * opacity * material.tintFactor).roundToInt().coerceIn(0, 255)
            canvas.drawRoundRect(left, top, right, bottom, xCorner, yCorner, paint)
            for (index in radii.indices step 2) {
                radii[index] = xCorner
                radii[index + 1] = yCorner
            }
            material.drawSurface(canvas, left, top, right, bottom, radii, strength, night,
                fill = true, rim = true, opacity = opacity)
            if (!reportedHandoff && animated && settled != null && fraction in 0.1f..0.9f) {
                reportedHandoff = true
                HookEntry.log("GLASS_FOLDER_HANDOFF progress=$fraction")
            }
        }

        private fun drawStock(canvas: Canvas, opacity: Int) {
            val bitmap = drawable as? BitmapDrawable
            if (bitmap != null) {
                val previous = bitmap.paint.alpha
                bitmap.paint.alpha = previous * opacity / 255
                try {
                    bitmap.draw(canvas)
                } finally {
                    bitmap.paint.alpha = previous
                }
                return
            }
            val rect = bounds
            val save = canvas.saveLayerAlpha(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat(), opacity)
            try {
                super.draw(canvas)
            } finally {
                canvas.restoreToCount(save)
            }
        }

        private fun cropShader(): BitmapShader? {
            val backdrop = blurView.get()?.takeIf { it.visibility == View.VISIBLE } ?: return null
            val info = blurInfo.get(backdrop) ?: return null
            if (getMode.invoke(info) != 1) return null
            val bitmap = getBitmap.invoke(info) as? Bitmap ?: return null
            if (bitmap.isRecycled) return null
            if (crop.get() !== bitmap) {
                crop = WeakReference(bitmap)
                source = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                cropBounds.setEmpty()
            }
            if (cropBounds != bounds) {
                cropBounds.set(bounds)
                matrix.setScale(bounds.width().toFloat() / bitmap.width, bounds.height().toFloat() / bitmap.height)
                matrix.postTranslate(bounds.left.toFloat(), bounds.top.toFloat())
                source?.setLocalMatrix(matrix)
            }
            return source
        }
    }
}
