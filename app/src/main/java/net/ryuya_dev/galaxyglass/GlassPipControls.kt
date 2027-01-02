package net.ryuya_dev.galaxyglass

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.VectorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** PiP のレイアウトで特定した標準ボタンだけを追跡する。 */
internal class GlassPipControls {
    private class Button(val effect: GlassSystemSurfaceEffect) {
        var artwork: VectorDrawable? = null
        var disk: VectorDisk? = null
        var stockBlur: Any? = null
        var appliedBlur: Any? = null
        var rows = emptyList<WeakReference<ViewGroup>>()
    }

    private class Row(val originallyClipped: Boolean, var buttons: Int)

    private val handles = mutableListOf<ModernHook.Handle>()
    private val buttons = WeakHashMap<View, Button>()
    @Volatile private var hasButtons = false
    private var retired = false
    private val actionRows = WeakHashMap<ViewGroup, Row>()
    private val vector by lazy { runCatching { VectorPaths() }.getOrNull() }
    private var blur: PipBlur? = null

    init {
        try {
            install()
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    private fun button(view: View): Button? = synchronized(buttons) {
        val button = buttons[view]
        // 最後のボタンが切断通知なしで回収された場合も、以後のフックを素通りさせる。
        if (button == null && buttons.isEmpty()) hasButtons = false
        button
    }

    private fun install() {
        val coordinates = Float::class.javaPrimitiveType
        handles += ModernHook.aroundMethod(View::class.java.getMethod("drawableHotspotChanged", coordinates, coordinates)) { chain ->
            if (!hasButtons) return@aroundMethod chain.proceed()
            val view = chain.thisObject as? View
            if (view != null) button(view)?.effect?.setPipHotspot(chain.getArg(0) as Float, chain.getArg(1) as Float)
            chain.proceed()
        }
        handles += ModernHook.aroundMethod(View::class.java.getMethod("setPressed", Boolean::class.javaPrimitiveType)) { chain ->
            if (!hasButtons) return@aroundMethod chain.proceed()
            val view = chain.thisObject as? View
            val result = chain.proceed()
            if (view != null) button(view)?.effect?.setPipPressed(view, view.isPressed && view.isEnabled)
            result
        }
        runCatching {
            PipBlur().also { native ->
                handles += ModernHook.aroundMethod(native.setInfo) { chain ->
                    if (!hasButtons) return@aroundMethod chain.proceed()
                    val view = chain.thisObject as? View ?: return@aroundMethod chain.proceed()
                    val button = button(view) ?: return@aroundMethod chain.proceed()
                    val stock = chain.getArg(0)
                    if (stock != null && stock === button.appliedBlur) return@aroundMethod chain.proceed()
                    val clearer = stock?.let { runCatching { native.clearer(it) }.getOrNull() }
                    val result = if (clearer == null) chain.proceed() else chain.proceed(arrayOf(clearer))
                    button.stockBlur = stock
                    button.appliedBlur = clearer
                    result
                }
            }
        }.onSuccess { blur = it }.onFailure {
            HookEntry.log("GLASS_PIP_BLUR_TONE_UNAVAILABLE ${it.javaClass.simpleName}")
        }
    }

    fun attach(view: View, effect: GlassSystemSurfaceEffect) = synchronized(buttons) {
        if (retired) return@synchronized
        val button = buttons.getOrPut(view) {
            Button(effect).also { binding ->
                val native = blur
                if (view.javaClass.name == ACTION_VIEW) {
                    binding.rows = allowActionExpansion(view)
                }
                if (native != null && view.javaClass.name == ACTION_VIEW) {
                    runCatching {
                        val stock = native.currentInfo(view) ?: return@runCatching
                        val clearer = native.clearer(stock) ?: return@runCatching
                        native.setInfo.invoke(view, clearer)
                        binding.stockBlur = stock
                        binding.appliedBlur = clearer
                    }.onFailure { HookEntry.log("GLASS_PIP_BUTTON_BLUR_UNAVAILABLE ${it.javaClass.simpleName}") }
                }
            }
        }
        hasButtons = buttons.isNotEmpty()
        updateArtwork(view, button)
        button.effect.setPipPressed(view, view.isPressed && view.isEnabled)
    }

    fun refreshArtwork(view: View) {
        synchronized(buttons) { buttons[view]?.let { updateArtwork(view, it) } }
    }

    private fun updateArtwork(view: View, button: Button) {
        if (view !is ImageButton) return
        val current = view.drawable as? VectorDrawable
        if (current === button.artwork) return
        button.disk?.restore()
        button.artwork = current
        button.disk = current?.let { runCatching { vector?.lighten(it) }.getOrNull() }
        if (button.disk != null) view.invalidate()
    }

    fun detach(view: View) {
        val button = synchronized(buttons) {
            buttons.remove(view).also { hasButtons = buttons.isNotEmpty() }
        } ?: return
        restore(view, button)
    }

    private fun restore(view: View, button: Button) {
        runCatching { button.disk?.restore() }
            .onFailure { HookEntry.log("GLASS_PIP_ARTWORK_RETIRE ${it.javaClass.simpleName}") }
        runCatching { releaseActionExpansion(button.rows) }
            .onFailure { HookEntry.log("GLASS_PIP_ROW_RETIRE ${it.javaClass.simpleName}") }
        val native = blur
        if (native != null && button.appliedBlur != null) {
            runCatching {
                if (native.currentInfo(view) === button.appliedBlur) native.setInfo.invoke(view, button.stockBlur)
            }.onFailure { HookEntry.log("GLASS_PIP_BLUR_RETIRE ${it.javaClass.simpleName}") }
        }
    }

    fun close() {
        val remaining = synchronized(buttons) {
            if (retired) return
            retired = true
            hasButtons = false
            buttons.snapshotPairs().also { buttons.clear() }
        }
        handles.releaseHooks()
        for ((view, button) in remaining) {
            restore(view, button)
            runCatching { button.effect.restore(view) }
                .onFailure { HookEntry.log("GLASS_PIP_BUTTON_RETIRE ${it.javaClass.simpleName}") }
        }
        blur = null
        // 弱参照のボタンが既に回収されていても、残った親のクリップ設定を復元する。
        synchronized(actionRows) {
            for ((row, state) in actionRows.snapshotPairs()) {
                runCatching { if (state.originallyClipped && !row.clipChildren) row.clipChildren = true }
                    .onFailure { HookEntry.log("GLASS_PIP_ROW_RETIRE ${it.javaClass.simpleName}") }
            }
            actionRows.clear()
        }
    }

    private fun allowActionExpansion(view: View): List<WeakReference<ViewGroup>> {
        // タッチ領域と寸法は維持し、押下時のリングが親の境界で切れないようにする。
        val rows = generateSequence(view.parent as? ViewGroup) { it.parent as? ViewGroup }
            .takeWhile { row ->
                val rawId = row.id
                rawId != View.NO_ID && (rawId ushr 24) != 0 && (rawId ushr 24) != 0xff &&
                    runCatching { row.resources.getResourceEntryName(rawId) in ACTION_ROW_IDS }.getOrDefault(false)
            }
            .toList()
        synchronized(actionRows) {
            rows.forEach { row ->
                val state = actionRows.getOrPut(row) { Row(row.clipChildren, 0) }
                if (state.buttons++ == 0 && state.originallyClipped) row.clipChildren = false
            }
        }
        return rows.map(::WeakReference)
    }

    private fun releaseActionExpansion(rows: List<WeakReference<ViewGroup>>) {
        synchronized(actionRows) {
            for (reference in rows) {
                val row = reference.get() ?: continue
                val state = actionRows[row] ?: continue
                if (--state.buttons == 0) {
                    if (state.originallyClipped && !row.clipChildren) row.clipChildren = true
                    actionRows.remove(row)
                }
            }
        }
    }

    private class VectorDisk(
        val drawable: VectorDrawable,
        val path: Any,
        val alpha: java.lang.reflect.Method,
        val writer: java.lang.reflect.Method,
        val original: Float,
    ) {
        fun restore() {
            if (alpha.invoke(path) == LIGHT_DISK_ALPHA) writer.invoke(path, original)
            drawable.invalidateSelf()
        }
    }

    // SystemUI 内で解決できない場合は標準のベクターを維持する。
    @SuppressLint("SoonBlockedPrivateApi")
    private class VectorPaths {
        private val state = VectorDrawable::class.java.getDeclaredField("mVectorState").accessible()
        private val group = state.type.getDeclaredField("mRootGroup").accessible()
        private val children = group.type.getDeclaredField("mChildren").accessible()
        private val fullPath = DexSymbols.findClass("android.graphics.drawable.VectorDrawable\$VFullPath")
        private val color = fullPath.getDeclaredMethod("getFillColor").apply { isAccessible = true }
        private val alpha = fullPath.getDeclaredMethod("getFillAlpha").apply { isAccessible = true }
        private val writer = fullPath.getDeclaredMethod("setFillAlpha", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }

        private fun firstPath(drawable: VectorDrawable): Any? =
            (children.get(group.get(state.get(drawable))) as? List<*>)?.firstOrNull()

        fun lighten(drawable: VectorDrawable): VectorDisk? {
            val original = firstPath(drawable) ?: return null
            // Samsung の 24 dp アイコンの先頭パスは不透明度 18% の黒い円。
            if (!fullPath.isInstance(original) || color.invoke(original) != Color.BLACK ||
                abs((alpha.invoke(original) as Float) - .18f) > .001f) return null
            drawable.mutate()
            val disk = firstPath(drawable) ?: return null
            val originalAlpha = alpha.invoke(disk) as Float
            writer.invoke(disk, LIGHT_DISK_ALPHA)
            drawable.invalidateSelf()
            return VectorDisk(drawable, disk, alpha, writer, originalAlpha)
        }
    }

    private class PipBlur {
        private val info = DexSymbols.findClass("android.view.SemBlurInfo")
        private val builder = DexSymbols.findClass("android.view.SemBlurInfo\$Builder")
        private val curve = info.getMethod("getColorCurve")
        private val fields = listOf("mSaturation", "mCurveBias", "mMinX", "mMaxX", "mMinY", "mMaxY")
            .map { curve.returnType.getField(it) }
        private val stock = builder.getMethod("getBlurPresetAttrs", Int::class.javaPrimitiveType)
            .invoke(null, 116) as FloatArray
        private val attachedInfo = View::class.java.getDeclaredField("mBlurInfo").accessible()
        val setInfo = View::class.java.getMethod("semSetBlurInfo", info)
        private val mode = info.getMethod("getBlurMode")
        private val radius = info.getMethod("getBlurRadius")
        private val corners = info.getMethod("getBackgroundBlurCornerRadius", FloatArray::class.java)
        private val background = info.getMethod("getBackgroundBlurColor")
        private val constructor = builder.getConstructor(Int::class.javaPrimitiveType)
        private val setRadius = builder.getMethod("setRadius", Int::class.javaPrimitiveType)
        private val float = Float::class.javaPrimitiveType
        private val setCorners = builder.getMethod("setBackgroundCornerRadius", float, float, float, float)
        private val setCurve = builder.getMethod("setColorCurve", float, float, float, float, float, float)
        private val build = builder.getMethod("build")

        fun currentInfo(view: View): Any? = attachedInfo.get(view)

        fun clearer(input: Any): Any? {
            if (mode.invoke(input) != 0 || (background.invoke(input) as Int) ushr 24 != 0) return null
            val currentCurve = curve.invoke(input) ?: return null
            if (fields.indices.any { abs(fields[it].getFloat(currentCurve) - stock[it + 1]) > .001f }) return null
            val oldRadius = radius.invoke(input) as Int
            if (oldRadius <= 0) return null
            val shape = FloatArray(4)
            corners.invoke(input, shape)
            val next = constructor.newInstance(0)
            setRadius.invoke(next, (oldRadius * .64f).roundToInt().coerceAtLeast(1))
            setCorners.invoke(next, shape[0], shape[1], shape[2], shape[3])
            // 白い記号の背後だけ輝度を少し下げて映像の色を保つ。
            setCurve.invoke(next, .08f, 0f, 0f, 255f, 0f, 226f)
            return build.invoke(next)
        }
    }

    private companion object {
        const val ACTION_VIEW = "com.android.wm.shell.pip2.phone.PipMenuActionView"
        const val LIGHT_DISK_ALPHA = .04f
        val ACTION_ROW_IDS = setOf("actions_group", "actions_container", "menu_container")

        fun java.lang.reflect.Field.accessible() = apply { isAccessible = true }
    }
}
