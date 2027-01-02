package net.ryuya_dev.galaxyglass

import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.ImageView
import androidx.annotation.RequiresApi
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.Bindings
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.ROUND_ICON_PREFIX
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.SLIDER_TRACK_PREFIX
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.isStandaloneRoundTile
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.isStandaloneSlider
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.matchesRoundIcon
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Modifier as JvmModifier
import java.util.WeakHashMap

/** メディア音量は 0～150 段階で、20 未満では白い進捗がアイコンの中央に届かない。 */
internal fun shouldUseLightVolumeIcon(stream: Int, volume: Int, dark: Boolean, sliderStrength: Int): Boolean =
    dark && sliderStrength > 0 && (volume <= 0 || (stream == 3 && volume < 20))

/** 標準の背景と低音量時のアイコン色を調整し、レイアウトとアニメーションは Samsung に任せる。 */
@RequiresApi(33)
internal class GlassQuickTiles(
    loader: ClassLoader,
    resources: Resources,
    private val level: () -> Int,
    private val editLevel: () -> Int,
    private val volumeLevel: () -> Int,
    private val dark: () -> Boolean,
    private val unlocked: () -> Boolean,
    private val pointer: () -> GlassPointer?,
    private val material: GlassMaterial,
    private val density: Float,
    private val backdrop: () -> GlassPanelBackdrop?,
    private val onDrawn: () -> Unit,
    private val onEditorDrawn: () -> Unit,
    private val onVolumeDrawn: () -> Unit,
    private val onSurface: (String, GlassSurfaceStage) -> Unit,
    previousDraws: Any? = null,
) {
    internal enum class Surface(val profile: GlassMaterial.Profile) {
        CARD(GlassMaterial.Profile.QUICK_CONTROL),
        CIRCLE_TILE(GlassMaterial.Profile.QUICK_CONTROL),
        GRID(GlassMaterial.Profile.QUICK_GROUP),
        SLIDER(GlassMaterial.Profile.QUICK_SLIDER),
        SIM_BAR(GlassMaterial.Profile.QUICK_GROUP),
        SIM_POPUP(GlassMaterial.Profile.SYSTEM_SURFACE),
        HEADER_ACTION(GlassMaterial.Profile.QUICK_CONTROL),
        DETAIL_PANEL(GlassMaterial.Profile.SYSTEM_SURFACE),
        PRIVACY_PANEL(GlassMaterial.Profile.PRIVACY_PANEL),
        HEADER_TOOLTIP(GlassMaterial.Profile.SYSTEM_SURFACE),
        SECURITY_FOOTER(GlassMaterial.Profile.QUICK_CONTROL),
        MEDIA(GlassMaterial.Profile.QUICK_GROUP),
        EMPTY_MEDIA(GlassMaterial.Profile.QUICK_GROUP),
        CONTROL_BAR(GlassMaterial.Profile.QUICK_GROUP),
        PANEL_SETTINGS(GlassMaterial.Profile.SYSTEM_SURFACE),
        PANEL_SUBMENU(GlassMaterial.Profile.SYSTEM_SURFACE),
        BRIGHTNESS_ACTIONS(GlassMaterial.Profile.QUICK_CONTROL),
        SOUNDCRAFT_ACTIONS(GlassMaterial.Profile.QUICK_CONTROL),
        DND_ACTIONS(GlassMaterial.Profile.QUICK_CONTROL),
        VOLUME_OPTIONS(GlassMaterial.Profile.SYSTEM_SURFACE),
        VOLUME_POPUP(GlassMaterial.Profile.SYSTEM_SURFACE),
        EDITOR(GlassMaterial.Profile.SYSTEM_SURFACE);

        val coreQuick: Boolean get() = this == CARD || this == GRID || this == SLIDER

        /** Compose の sRGB 色に限り、標準の色相を保ったまま背景の不透明度を下げる。 */
        fun backgroundColor(stock: Long, level: Int): Long {
            if (level <= 0 || stock and 0xffffffffL != 0L) return stock
            val alpha = (stock ushr 56).toInt() and 0xff
            val reduction = when (this) {
                SLIDER -> .85f
                CIRCLE_TILE -> {
                    val r = (stock ushr 48).toInt() and 0xff
                    val g = (stock ushr 40).toInt() and 0xff
                    val b = (stock ushr 32).toInt() and 0xff
                    val maxChannel = maxOf(r, g, b)
                    // 点灯中の白やアクセント色を残し、消灯中の半透明な白と区別する。
                    if (alpha >= 0xc0 && maxChannel >= 0xa0) .32f else .72f
                }
                CARD, SIM_BAR, EMPTY_MEDIA, CONTROL_BAR -> .70f
                EDITOR, PANEL_SETTINGS, PANEL_SUBMENU -> .45f
                PRIVACY_PANEL -> .24f
                else -> .55f
            }
            val adjustedAlpha = (alpha * (1f - reduction * level.coerceAtMost(100) / 100f)).toLong()
            return stock and 0x00ffffffffffffffL or (adjustedAlpha shl 56)
        }
    }

    /** トラックの描画中だけ、進捗やサムとは別に描かれる白い矩形を減光する。 */
    internal class SliderTrack(private val level: () -> Int) {
        private val drawing = ThreadLocal<Boolean>()
        private val sources = ArrayList<WeakReference<Any>>()

        // 結合型も同じ描画関数を使う。構成時と描画時に共通する進捗ラムダの同一性で区別する。
        @Synchronized
        fun bind(progress: Any?, standalone: Boolean) {
            if (progress == null) return
            for (index in sources.indices.reversed()) {
                val source = sources[index].get()
                if (source === progress) {
                    if (!standalone) sources.removeAt(index)
                    return
                }
                if (source == null) sources.removeAt(index)
            }
            if (standalone) sources.add(WeakReference(progress))
        }

        @Synchronized
        private fun matches(progress: Any?) = progress != null && sources.indices.any { sources[it].get() === progress }

        inline fun <T> draw(progress: Any?, content: () -> T): T {
            val previous = drawing.get()
            drawing.set(matches(progress))
            try {
                return content()
            } finally {
                if (previous == null) drawing.remove() else drawing.set(previous)
            }
        }

        fun rectColor(stock: Long): Long =
            if (stock == 0x26ffffff00000000L && drawing.get() == true) Surface.SLIDER.backgroundColor(stock, level())
            else stock
    }

    private data class Clip(val surface: Surface, val nativeShape: Any)
    private data class Size(val packed: Long, val layoutDirection: Any, val density: Float)
    private data class Frame(
        val canvas: Canvas,
        val outline: GlassQuickOutline.Geometry,
        val light: GlassGlint?,
        val screenX: Float,
        val screenY: Float,
    )

    private val failedSurfaces = mutableSetOf<Surface>()

    private fun strength(surface: Surface): Int {
        if (!unlocked() || surface in failedSurfaces) return 0
        return when (surface) {
            Surface.EDITOR, Surface.PANEL_SETTINGS, Surface.PANEL_SUBMENU -> editLevel()
            Surface.VOLUME_OPTIONS, Surface.VOLUME_POPUP -> volumeLevel()
            else -> level()
        }
    }

    private fun disable(surface: Surface, error: Exception) {
        if (failedSurfaces.add(surface)) {
            HookEntry.log("GLASS_QUICK_DRAW_UNAVAILABLE ${surface.name.lowercase()} ${error.javaClass.simpleName}")
        }
    }
    private val drawnSurfaces = mutableSetOf<Surface>()
    private val refractedSurfaces = mutableSetOf<Surface>()
    private val drawNodes = WeakHashMap<Any, Unit>()
    private val volumeIcons = WeakHashMap<View, Int>()
    private val updateVolumeLayout: Method?
    private val modifiers = object : LinkedHashMap<Clip, Any>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Clip, Any>?) = size > 24
    }
    private val invalidateDraw: Method?
    private val callbacks = GlassComposeCallbacks()
    private val registered = mutableMapOf<Method, Surface>()
    private val hooks = mutableListOf<ModernHook.Handle>()
    private lateinit var installResolved: (Bindings, GlassAppearance) -> Unit
    private var headerInstalled = false

    fun addResolvedTargets(dex: Bindings, options: GlassAppearance) {
        installResolved(dex, options)
        refresh()
    }

    init {
        fun type(name: String) = DexSymbols.findClass(name, false, loader)
        val modifier = type("androidx.compose.ui.Modifier")
        val emptyModifier = modifier.getField("Companion").get(null)
        val then = modifier.getMethod("then", modifier)
        val function = type("kotlin.jvm.functions.Function1")
        val invoke = function.methods.single { JvmModifier.isAbstract(it.modifiers) && it.parameterCount == 1 }
        val unit = type("kotlin.Unit").getField("INSTANCE").get(null)
        val scope = type("androidx.compose.ui.node.LayoutNodeDrawScope")
        val drawContent = scope.getMethod("drawContent")
        val getSize = scope.getMethod("getSize-NH-jbRc")
        val getLayoutDirection = scope.getMethod("getLayoutDirection")
        val getDensity = scope.getMethod("getDensity")
        val getContext = scope.getMethod("getDrawContext")
        val getCanvas = getContext.returnType.getMethod("getCanvas")
        val nativeCanvas = type("androidx.compose.ui.graphics.AndroidCanvas").getField("internalCanvas")
        require(nativeCanvas.type == Canvas::class.java && getSize.returnType == Long::class.javaPrimitiveType)
        val outline = GlassQuickOutline(loader)
        val drawNode = runCatching { scope.getField("drawNode") }.getOrNull()
        invalidateDraw = drawNode?.let { node ->
            runCatching { type("androidx.compose.ui.node.DrawModifierNodeKt").getMethod("invalidateDraw", node.type) }.getOrNull()
        }
        val coordinatorMethod = drawNode?.let {
            try {
                val node = type("androidx.compose.ui.node.DelegatableNode")
                type("androidx.compose.ui.node.DelegatableNodeKt")
                    .getMethod("requireCoordinator-64DMado", node, Int::class.javaPrimitiveType)
            } catch (_: Throwable) {
                null
            }
        }
        val positionMethod = try {
            coordinatorMethod?.returnType?.getMethod("localToScreen-MK-Hz9U", Long::class.javaPrimitiveType)
        } catch (_: Throwable) {
            null
        }
        val draw = type("androidx.compose.ui.draw.DrawModifierKt").getMethod("drawWithContent", modifier, function)

        fun overlayDraw(surface: Surface, nativeShape: Any): InvocationHandler {
            var lastSize: Size? = null
            var geometry: GlassQuickOutline.Geometry? = null

            fun frame(nativeScope: Any, node: Any?): Frame? {
                val packed = getSize.invoke(nativeScope) as Long
                val width = Float.fromBits((packed ushr 32).toInt())
                val height = Float.fromBits(packed.toInt())
                if (!width.isFinite() || !height.isFinite() || width < 14 * density || height < 14 * density) return null
                val direction = requireNotNull(getLayoutDirection.invoke(nativeScope))
                val currentDensity = getDensity.invoke(nativeScope) as Float
                val previousSize = lastSize
                if (previousSize == null || previousSize.packed != packed ||
                    previousSize.layoutDirection !== direction || previousSize.density != currentDensity
                ) {
                    val size = Size(packed, direction, currentDensity)
                    geometry = outline.read(nativeShape, size.packed, size.layoutDirection, nativeScope)
                    lastSize = size
                }
                val shape = geometry ?: return null
                val canvas = nativeCanvas.get(getCanvas.invoke(getContext.invoke(nativeScope))) as Canvas
                if (!canvas.isHardwareAccelerated) return null
                // プライバシー設定では標準の背景と一枚の着色プレートを使い、光を動かさない。
                if (surface == Surface.PRIVACY_PANEL) {
                    return Frame(canvas, shape, null, Float.NaN, Float.NaN)
                }
                val touch = pointer()
                if (touch == null && backdrop()?.isDrawReady() != true) {
                    return Frame(canvas, shape, null, Float.NaN, Float.NaN)
                }
                if (node == null || coordinatorMethod == null || positionMethod == null) {
                    return Frame(canvas, shape, null, Float.NaN, Float.NaN)
                }
                val position = try {
                    val coordinator = coordinatorMethod.invoke(null, node, COORDINATOR_MASK)
                    positionMethod.invoke(coordinator, ZERO_OFFSET) as Long
                } catch (_: Throwable) {
                    return Frame(canvas, shape, null, Float.NaN, Float.NaN)
                }
                val screenX = Float.fromBits((position ushr 32).toInt())
                val screenY = Float.fromBits(position.toInt())
                val light = if (screenX.isFinite() && screenY.isFinite()) {
                    touch?.onSurface(screenX, screenY, width, height, density)
                } else null
                return Frame(canvas, shape, light, screenX, screenY)
            }

            return InvocationHandler { proxy, called, args ->
                when (called.name) {
                    invoke.name -> {
                        val nativeScope = requireNotNull(args?.firstOrNull())
                        val node = drawNode?.get(nativeScope)
                        if (invalidateDraw != null && node != null && !drawNodes.containsKey(node)) drawNodes[node] = Unit
                        val strength = strength(surface)
                        val mode = dark()
                        val frame = if (strength > 0) {
                            try { frame(nativeScope, node) } catch (error: Exception) {
                                disable(surface, error)
                                null
                            }
                        } else null
                        if (frame != null) drawFrame(frame, strength, mode, surface, rim = false)
                        drawContent.invoke(nativeScope)
                        if (frame != null && surface !in failedSurfaces) {
                            drawFrame(frame, strength, mode, surface, rim = true)
                            if (surface !in failedSurfaces && drawnSurfaces.add(surface)) {
                                HookEntry.log("GLASS_QUICK_SURFACE ${surface.name.lowercase()}")
                                report(surface, GlassSurfaceStage.DRAWN)
                            }
                            if (surface !in failedSurfaces) {
                                if (surface == Surface.EDITOR || surface == Surface.PANEL_SETTINGS ||
                                    surface == Surface.PANEL_SUBMENU) onEditorDrawn()
                                else if (surface == Surface.VOLUME_OPTIONS || surface == Surface.VOLUME_POPUP) onVolumeDrawn()
                                else onDrawn()
                            }
                        }
                        unit
                    }
                    "equals" -> proxy === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "One UI glass ${surface.name.lowercase()} background"
                    else -> null
                }
            }
        }
        fun overlay(surface: Surface, nativeShape: Any): Any = modifiers.getOrPut(Clip(surface, nativeShape)) {
            val callback = callbacks.create(arrayOf("overlay", surface.name, nativeShape),
                function, drawContent, invoke, unit, overlayDraw(surface, nativeShape))
            requireNotNull(draw.invoke(null, emptyModifier, callback))
        }
        val drawingSurface = ThreadLocal<Surface>()
        val masks = mutableMapOf<Surface, Any>()
        fun maskDraw(surface: Surface): InvocationHandler =
            InvocationHandler { proxy, called, args ->
                when (called.name) {
                    invoke.name -> {
                        val nativeScope = requireNotNull(args?.firstOrNull())
                        val previous = drawingSurface.get()
                        if (strength(surface) > 0) drawingSurface.set(surface)
                        try {
                            drawContent.invoke(nativeScope)
                        } finally {
                            if (previous == null) drawingSurface.remove() else drawingSurface.set(previous)
                        }
                        unit
                    }
                    "equals" -> proxy === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "One UI glass background tint ${surface.name.lowercase()}"
                    else -> null
                }
            }
        fun mask(surface: Surface): Any = masks.getOrPut(surface) {
            val callback = callbacks.create(arrayOf("mask", surface.name),
                function, drawContent, invoke, unit, maskDraw(surface))
            requireNotNull(draw.invoke(null, emptyModifier, callback))
        }

        callbacks.reconnect(previousDraws, drawContent, unit) { descriptor ->
            val surface = Surface.entries.firstOrNull { it.name == descriptor.getOrNull(1) }
                ?: return@reconnect null
            when (descriptor.firstOrNull()) {
                "mask" -> maskDraw(surface)
                "overlay" -> descriptor.getOrNull(2)?.let { overlayDraw(surface, it) }
                else -> null
            }
        }
        try {
            installNativePlates(loader, resources, modifier, then, drawingSurface, ::mask, ::overlay)
        } catch (error: Throwable) {
            callbacks.detach()
            releaseHooks()
            throw error
        }
        runCatching { installEditorButtons(loader, resources, modifier, then, ::overlay) }
            .onFailure { HookEntry.log("GLASS_QUICK_EDITOR_BUTTONS_UNAVAILABLE ${it.javaClass.simpleName}") }
        updateVolumeLayout = runCatching { installVolumeIconContrast(loader, resources) }
            .onFailure { HookEntry.log("GLASS_QUICK_VOLUME_ICON_UNAVAILABLE ${it.javaClass.simpleName}") }
            .getOrNull()
    }

    private enum class PlateMode { CLIP, FILL, CLIPPED_FILL, BOX, ROW, SUBMENU }
    private data class Renderer(
        val surface: Surface,
        val owner: String,
        val method: String,
        val mode: PlateMode,
        val parameters: Int? = null,
        val row: Int = 1,
    )

    private class RenderPass(val renderer: Renderer, val surface: Surface) {
        var clipModifier: Any? = null
        var nativeShape: Any? = null
        var boxShape: Any? = null
        var transparentSliderBox = false
        var rows = 0
        var bound = false
    }

    private fun installNativePlates(
        loader: ClassLoader, resources: Resources, modifier: Class<*>, then: Method,
        drawingSurface: ThreadLocal<Surface>, mask: (Surface) -> Any, overlay: (Surface, Any) -> Any,
    ) {
        fun type(name: String) = DexSymbols.findClass(name, false, loader)
        val shape = type("androidx.compose.ui.graphics.Shape")
        val rounded = type("androidx.compose.foundation.shape.RoundedCornerShape")
        val roundedShape = type("androidx.compose.foundation.shape.RoundedCornerShapeKt")
            .getDeclaredMethod("RoundedCornerShape-0680j_4", Float::class.javaPrimitiveType)
        val rowShape = requireNotNull(roundedShape.invoke(null, 18f))
        val rectangle = type("androidx.compose.ui.graphics.RectangleShapeKt").getField("RectangleShape").get(null)
        val clip = type("androidx.compose.ui.draw.ClipKt").getMethod("clip", modifier, shape)
        val fill = type("androidx.compose.foundation.BackgroundKt").getDeclaredMethod("background-bw27NRU",
            modifier, Long::class.javaPrimitiveType, shape)
        val fillWidth = type("androidx.compose.foundation.layout.SizeKt").getDeclaredMethod("fillMaxWidth\$default",
            modifier, Float::class.javaPrimitiveType, Int::class.javaPrimitiveType, Any::class.java)
        val box = runCatching {
            type("com.android.systemui.samsung.quicksetting.ui.common.uielement.BoxWithOutlineKt").declaredMethods.single {
                it.name.startsWith("BoxWithOutline-") && it.parameterCount == 10 &&
                    it.parameterTypes[0] == modifier && it.parameterTypes[4] == Long::class.javaPrimitiveType &&
                    it.parameterTypes[5] == rounded
            }
        }.getOrNull()
        val boxMode = if (box != null) PlateMode.BOX else PlateMode.CLIPPED_FILL
        val animatedVisibility = type("androidx.compose.animation.AnimatedVisibilityKt").declaredMethods.single {
            it.name == "AnimatedVisibility" && it.parameterCount == 9 && it.parameterTypes[0] == Boolean::class.javaPrimitiveType
                && it.parameterTypes[1] == modifier
        }
        val background = type("androidx.compose.foundation.BackgroundNode")
        val backgroundDraw = background.getDeclaredMethod("draw", type("androidx.compose.ui.node.LayoutNodeDrawScope"))
        val color = background.getField("color")
        val active = ThreadLocal<RenderPass>()
        hooks += ModernHook.aroundMethod(backgroundDraw) { chain ->
            val surface = drawingSurface.get() ?: return@aroundMethod chain.proceed()
            val node = chain.thisObject
            val stock = color.getLong(node)
            val adjusted = surface.backgroundColor(stock, strength(surface))
            drawingSurface.remove()
            try {
                if (adjusted != stock) color.setLong(node, adjusted)
                chain.proceed()
            } finally {
                if (adjusted != stock) color.setLong(node, stock)
                drawingSurface.set(surface)
            }
        }
        hooks += ModernHook.aroundMethod(clip) { chain ->
            val result = chain.proceed()
            val pass = active.get() ?: return@aroundMethod result
            val nativeShape = chain.getArg(1)
            if (pass.bound || !rounded.isInstance(nativeShape)) return@aroundMethod result
            // 壁紙付きのバーは BoxWithOutline が背景を省くので、同じ形のクリップに一度だけ重ねる。
            val mode = if (pass.transparentSliderBox && pass.boxShape === nativeShape) PlateMode.CLIP else pass.renderer.mode
            when (mode) {
                PlateMode.CLIP -> {
                    pass.bound = true
                    then.invoke(result, overlay(pass.surface, requireNotNull(nativeShape)))
                }
                PlateMode.CLIPPED_FILL, PlateMode.SUBMENU -> {
                    pass.clipModifier = result
                    pass.nativeShape = nativeShape
                    result
                }
                else -> result
            }
        }
        if (box != null) {
            hooks += ModernHook.aroundMethod(box) { chain ->
                val pass = active.get() ?: return@aroundMethod chain.proceed()
                if (pass.bound || pass.renderer.mode != PlateMode.BOX) return@aroundMethod chain.proceed()
                pass.boxShape = chain.getArg(5)
                pass.transparentSliderBox = pass.surface == Surface.SLIDER && chain.getArg(4) == 0L
                try {
                    chain.proceed()
                } finally {
                    pass.boxShape = null
                    pass.transparentSliderBox = false
                }
            }
            ModernHook.deoptimize(box)
        }
        hooks += ModernHook.aroundMethod(fill) { chain ->
            val pass = active.get() ?: return@aroundMethod chain.proceed()
            if (pass.bound) return@aroundMethod chain.proceed()
            val shapeArg = chain.getArg(2)
            val stock = chain.getArg(1) as Long
            if (stock and 0xffffffffL != 0L || stock ushr 56 < 6L) return@aroundMethod chain.proceed()
            if (pass.renderer.mode == PlateMode.SUBMENU && pass.nativeShape != null && shapeArg === rectangle) {
                val args = chain.args.toTypedArray()
                args[0] = then.invoke(args[0], mask(pass.surface))
                return@aroundMethod chain.proceed(args)
            }
            val nativeShape = when (pass.renderer.mode) {
                PlateMode.BOX -> pass.boxShape?.takeIf { it === shapeArg || shapeArg === rectangle }
                PlateMode.FILL -> shapeArg?.takeIf(rounded::isInstance)
                PlateMode.CLIPPED_FILL -> pass.nativeShape?.takeIf {
                    shapeArg === rectangle && chain.getArg(0) === pass.clipModifier
                }
                else -> null
            } ?: return@aroundMethod chain.proceed()
            pass.bound = true
            val args = chain.args.toTypedArray()
            if (pass.surface == Surface.CIRCLE_TILE) {
                // 丸型タイルだけは屈折の上に標準の点灯色を重ね、縁の光を最前面に描く。
                args[0] = then.invoke(args[0], overlay(pass.surface, nativeShape))
                args[0] = then.invoke(args[0], mask(pass.surface))
                return@aroundMethod chain.proceed(args)
            }
            args[0] = then.invoke(args[0], mask(pass.surface))
            then.invoke(chain.proceed(args), overlay(pass.surface, nativeShape))
        }
        hooks += ModernHook.aroundMethod(animatedVisibility) { chain ->
            val pass = active.get() ?: return@aroundMethod chain.proceed()
            val nativeShape = pass.nativeShape
            if (pass.renderer.mode != PlateMode.SUBMENU || nativeShape == null || pass.bound) {
                return@aroundMethod chain.proceed()
            }
            pass.bound = true
            val args = chain.args.toTypedArray()
            args[1] = then.invoke(args[1], overlay(pass.surface, nativeShape))
            args[7] = (args[7] as Int) and 0b1110000.inv()
            args[8] = (args[8] as Int) and 0b10.inv()
            chain.proceed(args)
        }
        hooks += ModernHook.aroundMethod(fillWidth) { chain ->
            val result = chain.proceed()
            val pass = active.get() ?: return@aroundMethod result
            if (pass.renderer.mode != PlateMode.ROW || pass.bound || ++pass.rows != pass.renderer.row) {
                return@aroundMethod result
            }
            pass.bound = true
            then.invoke(result, overlay(pass.surface, rowShape))
        }

        var sliderTrack: SliderTrack? = null
        fun register(dex: Bindings?, options: GlassAppearance?) {
            val qs = "com.android.systemui.samsung.quicksetting.ui."
            val tiles = qs + "tiles."
            val standaloneBar = tiles + "BidirectionalBarKt"
            val media = qs + "media.components."
            val panel = qs + "panel."
            val settings = qs + "settings."
            val details = qs + "details."
            // 合成ラムダクラス（$$ExternalSyntheticLambda*）はハードコード番号へ無条件フォールバックせず、
            // DexKit で構造解決できた場合のみ登録する。マングル済みメソッドは接頭辞＋契約検証（single）で解決する。
            val renderers = listOfNotNull(
                Renderer(Surface.CARD, tiles + "IconTextTileBackgroundKt", "IconTextTileBackground",
                    boxMode, if (box != null) 4 else 3),
                Renderer(Surface.CIRCLE_TILE, tiles + "RoundIconKt", dex?.roundIconMethodName ?: ROUND_ICON_PREFIX, boxMode),
                Renderer(Surface.GRID, tiles + "QuickTileBoxKt", "QuickTileBox", PlateMode.CLIP, 5),
                Renderer(Surface.SLIDER, tiles + "IconProgressBarWithTileKt", dex?.sliderMethodName ?: "IconProgressBarWithTile-", PlateMode.CLIP),
                // 単独バーはサブコンポーズ時に、8.5 はクリップ直後、9 は BoxWithOutline 内で背景を付ける。
                Renderer(Surface.SLIDER, standaloneBar, dex?.standaloneSliderMethodName ?: "BidirectionalBar-", boxMode),
                dex?.simBarClass?.let { Renderer(Surface.SIM_BAR, it, "invoke", boxMode, 3) },
                Renderer(Surface.SIM_POPUP, "base.packages.SystemUI.samsung.compose_qs.src." + tiles +
                    "MultiSIMPreferredPopupKt", "MultiSIMPreferredPopup", PlateMode.CLIPPED_FILL),
                Renderer(Surface.DETAIL_PANEL, details + "PopupDetailSceneKt", dex?.detailBgMethodName ?: "DetailBG-", PlateMode.FILL),
                if (dex?.headerTooltipClass != null && dex.surfaceContentClass != null) {
                    Renderer(Surface.HEADER_TOOLTIP, dex.headerTooltipClass, "invoke", PlateMode.FILL, 3)
                } else null,
                dex?.securityFooterClass?.let { Renderer(Surface.SECURITY_FOOTER, it, "invoke", PlateMode.ROW, 3) },
                Renderer(Surface.MEDIA, media + "OneUI90MediaPlayerPageKt", dex?.oneUi90MediaMethodName ?: "OneUI90MediaPlayerPage-", PlateMode.CLIPPED_FILL),
                Renderer(Surface.MEDIA, media + "MediaPlayerPageKt", dex?.mediaMethodName ?: "MediaPlayerPage-", PlateMode.CLIPPED_FILL),
                dex?.controlBarClass?.let { Renderer(Surface.CONTROL_BAR, it, "invoke", boxMode, 3) },
                Renderer(Surface.PANEL_SETTINGS, settings + "PanelSettingGroupKt", "PanelSettingGroup", PlateMode.CLIPPED_FILL),
                Renderer(Surface.PANEL_SETTINGS, settings + "PanelSettingViewTypeSelectorKt", "PanelSettingViewTypeSelector", PlateMode.CLIPPED_FILL),
                Renderer(Surface.PANEL_SUBMENU, settings + "SubMenuContainerKt", "SubMenuContainer", PlateMode.SUBMENU),
                Renderer(Surface.BRIGHTNESS_ACTIONS, details + "SecBrightnessDetailSceneKt", "BrightBarDetailCommandButtons", PlateMode.ROW),
                Renderer(Surface.SOUNDCRAFT_ACTIONS, details + "soundcraft.SoundCraftMainKt", "DetailCommandButtons", PlateMode.ROW, row = 2),
                dex?.dndActions?.let { Renderer(Surface.DND_ACTIONS, it.owner, it.method, PlateMode.ROW, it.parameters) },
                Renderer(Surface.EDITOR, panel + "ContextMenuKt", "ContextMenu-", PlateMode.FILL, 9),
                Renderer(Surface.VOLUME_OPTIONS,
                    "com.android.systemui.volume.panel.component.selector.ui.composable.VolumePanelRadioButtonsKt",
                    dex?.volumeRadioMethodName ?: "VolumePanelRadioButtonBar-", PlateMode.FILL),
                Renderer(Surface.VOLUME_POPUP,
                    "com.android.systemui.volume.panel.component.popup.ui.composable.VolumePanelPopup",
                    "PopupComposable", PlateMode.ROW, 4, row = 2),
            ) + dex?.emptyMediaClasses.orEmpty().map { Renderer(Surface.EMPTY_MEDIA, it, "invoke", boxMode, 3) }
            for (renderer in renderers) runCatching {
                if (options != null && !when (renderer.surface) {
                    Surface.VOLUME_OPTIONS, Surface.VOLUME_POPUP -> options.volume
                    Surface.PANEL_SETTINGS, Surface.PANEL_SUBMENU, Surface.EDITOR -> options.systemSurfaces
                    else -> options.quick
                }) return@runCatching
                if (renderer.surface == Surface.HEADER_TOOLTIP) {
                    // PlainTooltip は Material3 Surface のコンテンツラムダへ背景描画を委譲する。
                    val surface = type("androidx.compose.material3.SurfaceKt")
                    val surfaceMethod = dex?.surfaceMethodName
                    val surfaceTarget = surface.declaredMethods.single {
                        if (surfaceMethod != null) it.name == surfaceMethod else it.name.startsWith("surface-")
                    }
                    ModernHook.deoptimize(surfaceTarget)
                    val contentClass = checkNotNull(dex?.surfaceContentClass) { "Surface content lambda unresolved" }
                    val content = type(contentClass)
                    ModernHook.deoptimize(content.getDeclaredMethod("invoke", Any::class.java, Any::class.java))
                }
                val method = type(renderer.owner).declaredMethods.single {
                    (it.name == renderer.method || (renderer.method.endsWith("-") && it.name.startsWith(renderer.method))) &&
                        (renderer.parameters == null || it.parameterCount == renderer.parameters) &&
                        (renderer.surface != Surface.CIRCLE_TILE || matchesRoundIcon(it.parameterTypes, modifier))
                }
                val bidirectional = renderer.owner == standaloneBar
                if (bidirectional) {
                    val parameters = method.parameterTypes
                    check((parameters.size == 17 || parameters.size == 19) && parameters[0] == modifier &&
                        parameters[1].name == "kotlin.jvm.functions.Function0" &&
                        parameters[12].name == "kotlin.jvm.functions.Function1")
                    if (sliderTrack == null) {
                        runCatching { installSliderTrack(loader, method.declaringClass, dex?.sliderTrackMethodName) }
                            .onSuccess { sliderTrack = it }
                            .onFailure { HookEntry.log("GLASS_QUICK_TRACK_UNAVAILABLE ${it.javaClass.simpleName}") }
                    }
                }
                if (method in registered) return@runCatching
                val isPrivacyPanel = if (renderer.surface == Surface.DETAIL_PANEL) {
                    privacyPanelMatcher(method)
                } else null
                ModernHook.deoptimize(method)
                hooks += ModernHook.aroundMethod(method) { chain ->
                    val previous = active.get()
                    if (bidirectional) {
                        val progress = chain.getArg(1)
                        val selected = previous?.surface != Surface.SLIDER &&
                            isStandaloneSlider(progress?.javaClass?.name, chain.getArg(12)?.javaClass?.name)
                        sliderTrack?.bind(progress, selected)
                        if (!selected) return@aroundMethod chain.proceed()
                    }
                    if (renderer.surface == Surface.CIRCLE_TILE && (previous != null ||
                            !isStandaloneRoundTile(chain.getArg(1)?.javaClass?.name, chain.getArg(10) as Boolean))) {
                        return@aroundMethod chain.proceed()
                    }
                    val surface = if (isPrivacyPanel != null && isPrivacyPanel.invoke(chain.getArg(2))) {
                        Surface.PRIVACY_PANEL
                    } else renderer.surface
                    active.set(RenderPass(renderer, surface))
                    try {
                        chain.proceed()
                    } finally {
                        if (previous == null) active.remove() else active.set(previous)
                    }
                }
                registered[method] = renderer.surface
                report(renderer.surface, GlassSurfaceStage.FOUND)
                if (isPrivacyPanel != null) report(Surface.PRIVACY_PANEL, GlassSurfaceStage.FOUND)
                HookEntry.log("GLASS_QUICK_PLATE_READY ${renderer.surface.name.lowercase()} ${method.name}")
            }.onFailure {
                HookEntry.log("GLASS_QUICK_PLATE_UNAVAILABLE ${renderer.owner} ${it.javaClass.simpleName}")
            }
        }
        register(null, null)
        installResolved = { dex, options ->
            register(dex, options)
            if (options.quick && !headerInstalled) {
                runCatching { installHeaderActions(loader, resources, modifier, then, overlay, dex) }
                    .onSuccess { headerInstalled = true }
                    .onFailure { HookEntry.log("GLASS_QUICK_HEADER_ACTIONS_UNAVAILABLE ${it.javaClass.simpleName}") }
            }
        }
        // 音量パネルなどだけが解決された場合は汎用フックを解除し、従来のバーに切り替える。
        check(registered.values.any { it.coreQuick }) { "No core Quick Panel Compose plates resolved" }
    }

    private fun installVolumeIconContrast(loader: ClassLoader, resources: Resources): Method {
        val owner = DexSymbols.findClass("com.android.systemui.volume.view.icon.QPVolumeIcon", false, loader)
            .asSubclass(View::class.java)
        val updateLayout = owner.getDeclaredMethod("updateLayout", Int::class.javaPrimitiveType).apply {
            check(returnType == Void.TYPE && !JvmModifier.isStatic(modifiers))
            isAccessible = true
        }
        val supportsAnimated = owner.getDeclaredMethod("getSupportAnimatedIcon").apply {
            check(returnType == Boolean::class.javaPrimitiveType && !JvmModifier.isStatic(modifiers))
            isAccessible = true
        }
        val iconField = owner.getDeclaredField("icon").apply {
            check(type == View::class.java && !JvmModifier.isStatic(modifiers))
            isAccessible = true
        }
        val streamField = owner.getDeclaredField("stream").apply {
            check(type == Int::class.javaPrimitiveType && !JvmModifier.isStatic(modifiers))
            isAccessible = true
        }

        fun id(name: String) = resources.getIdentifier(name, "id", "com.android.systemui")
        val defaultId = id("volume_default_icon")
        val animatedIds = intArrayOf(
            id("volume_icon_mute_splash"), id("volume_media_icon_mute"), id("volume_media_icon_note"),
            id("volume_media_icon_wave_l"), id("volume_media_icon_wave_s"),
        )
        val white = ColorStateList.valueOf(Color.WHITE)
        fun View.image(id: Int): ImageView? = if (id == 0) null else findViewById<View>(id) as? ImageView

        ModernHook.deoptimize(updateLayout)
        hooks += ModernHook.aroundMethod(updateLayout) { chain ->
            // 純正のレイアウトと警告色の設定を先に完了させ、暗いガラス上でだけ白に変える。
            val result = chain.proceed()
            val view = chain.thisObject as? View ?: return@aroundMethod result
            val volume = chain.getArg(0) as Int
            synchronized(volumeIcons) { volumeIcons[view] = volume }
            runCatching {
                val stream = streamField.getInt(view)
                if (!shouldUseLightVolumeIcon(stream, volume, dark(), strength(Surface.SLIDER))) return@runCatching
                val icon = iconField.get(view) as? View ?: return@runCatching
                if (supportsAnimated.invoke(view) == true) {
                    for (id in animatedIds) icon.image(id)?.imageTintList = white
                } else {
                    (icon as? ImageView ?: icon.image(defaultId))?.imageTintList = white
                }
            }
            result
        }
        return updateLayout
    }

    private fun refreshVolumeIcons() {
        val updateLayout = updateVolumeLayout ?: return
        val snapshot = synchronized(volumeIcons) { volumeIcons.snapshotPairs() }
        for ((view, volume) in snapshot) {
            if (!view.isAttachedToWindow) continue
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runCatching { updateLayout.invoke(view, volume) }
            } else {
                view.post {
                    if (!view.isAttachedToWindow) return@post
                    // 待機中に音量が変わった場合は新しい値を優先し、解除後は退避した値で復元する。
                    val latest = synchronized(volumeIcons) { volumeIcons[view] } ?: volume
                    runCatching { updateLayout.invoke(view, latest) }
                }
            }
        }
    }

    private fun installSliderTrack(loader: ClassLoader, owner: Class<*>, resolvedName: String?): SliderTrack? {
        val track = owner.declaredMethods.singleOrNull {
            if (resolvedName != null) it.name == resolvedName else it.name.startsWith(SLIDER_TRACK_PREFIX)
        } ?: return null
        val parameters = track.parameterTypes
        val long = Long::class.javaPrimitiveType
        val scope = "androidx.compose.ui.graphics.drawscope."
        if (!JvmModifier.isStatic(track.modifiers) || track.returnType != Void.TYPE || parameters.size != 7 ||
            parameters[0].name != scope + "DrawScope" || parameters[1].name != "kotlin.jvm.functions.Function0" ||
            parameters[2] != Boolean::class.javaPrimitiveType || parameters[3].name != "androidx.compose.ui.unit.LayoutDirection" ||
            parameters[4] != long || parameters[5] != long || parameters[6] != long
        ) return null

        // One UI 9 が直接呼ぶ既定引数版を優先し、委譲先との二重フックを避ける。
        fun type(name: String) = DexSymbols.findClass(name, false, loader)
        val drawScope = parameters[0]
        val rectArgs = arrayOf(long, long, long, Float::class.javaPrimitiveType,
            type(scope + "DrawStyle"), type("androidx.compose.ui.graphics.ColorFilter"), Int::class.javaPrimitiveType)
        val tint = SliderTrack { strength(Surface.SLIDER) }
        fun hookRect(rect: Method, colorIndex: Int) = ModernHook.aroundMethod(rect) { chain ->
            val stock = chain.getArg(colorIndex) as Long
            val adjusted = tint.rectColor(stock)
            if (adjusted == stock) return@aroundMethod chain.proceed()
            val args = chain.args.toTypedArray()
            args[colorIndex] = adjusted
            chain.proceed(args)
        }
        ModernHook.deoptimize(track)
        val context = ModernHook.aroundMethod(track) { chain -> tint.draw(chain.getArg(1)) { chain.proceed() } }
        try {
            val draw = runCatching {
                hookRect(drawScope.getDeclaredMethod("drawRect-n-J9OG0\$default", drawScope, *rectArgs, Int::class.javaPrimitiveType), 1)
            }.getOrElse {
                hookRect(type(scope + "CanvasDrawScope").getDeclaredMethod("drawRect-n-J9OG0", *rectArgs), 0)
            }
            hooks += context
            hooks += draw
        } catch (error: Throwable) {
            context.unhook()
            throw error
        }
        HookEntry.log("GLASS_QUICK_TRACK_READY ${track.name}")
        return tint
    }

    private fun privacyPanelMatcher(detailBackground: Method): ((Any?) -> Boolean)? =
        runCatching {
            // 初回構成と遷移時の DetailBG は同じタイルモデルを受け取る。
            val transitionTile = detailBackground.parameterTypes[2].getField("tile")
            val tileSpec = transitionTile.type.getField("spec")
            check(tileSpec.type == String::class.java)
            val matches: (Any?) -> Boolean = { transition ->
                try {
                    val tile = transition?.let(transitionTile::get)
                    tile != null && tileSpec.get(tile) == "ScreenPrivacy"
                } catch (_: ReflectiveOperationException) {
                    false
                }
            }
            matches
        }.onFailure {
            HookEntry.log("GLASS_QUICK_PRIVACY_PANEL_UNAVAILABLE ${it.javaClass.simpleName}")
        }.getOrNull()

    private fun installHeaderActions(loader: ClassLoader, resources: Resources, modifier: Class<*>, then: Method,
        overlay: (Surface, Any) -> Any, dex: Bindings) {
        fun type(name: String) = DexSymbols.findClass(name, false, loader)
        val icons = listOf("tw_ic_ab_edit_mtrl", "tw_ic_ab_power_mtrl", "tw_ic_ab_setting_mtrl").mapNotNull {
            resources.getIdentifier(it, "drawable", "com.android.systemui").takeIf { id -> id != 0 }
        }.toSet()
        check(icons.isNotEmpty())
        val headerActionClass = dex.headerActionClass
        val headerActionIconField = dex.headerActionIconField
        if (headerActionClass == null || headerActionIconField == null) {
            HookEntry.log("GLASS_QUICK_HEADER_ACTIONS_SKIPPED reason=dexkit_unresolved")
            return
        }
        val circle = requireNotNull(type("androidx.compose.foundation.shape.RoundedCornerShapeKt")
            .getField("CircleShape").get(null))
        val sizeType = type("androidx.compose.foundation.layout.SizeKt")
        val size = dex.sizeMethodName?.let {
            sizeType.getDeclaredMethod(it, modifier, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        } ?: sizeType.declaredMethods.single { method ->
            method.name.startsWith("size-") &&
                method.parameterCount == 3 &&
                method.parameterTypes[0] == modifier &&
                method.parameterTypes[1] == Float::class.javaPrimitiveType &&
                method.parameterTypes[2] == Float::class.javaPrimitiveType
        }
        // DexKit で構造解決したボタン生成ラムダと drawable ID フィールドを契約検証付きでフックする。
        val owner = type(headerActionClass)
        val renderer = owner.getDeclaredMethod("invoke", Any::class.java, Any::class.java)
        val icon = owner.getDeclaredField(headerActionIconField).apply { isAccessible = true }
        check(icon.type == Int::class.javaPrimitiveType) { "Header action icon field contract mismatch" }
        val headerButton = ThreadLocal<Boolean>()
        val hook = ModernHook.aroundMethod(size) { chain ->
            val result = chain.proceed()
            if (headerButton.get() != true) return@aroundMethod result
            headerButton.remove()
            then.invoke(result, overlay(Surface.HEADER_ACTION, circle))
        }
        try {
            ModernHook.deoptimize(renderer)
            val action = ModernHook.aroundMethod(renderer) { chain ->
                if (icon.getInt(chain.thisObject) !in icons) {
                    return@aroundMethod chain.proceed()
                }
                val previous = headerButton.get()
                headerButton.set(true)
                try {
                    chain.proceed()
                } finally {
                    if (previous == null) headerButton.remove() else headerButton.set(previous)
                }
            }
            hooks += hook
            hooks += action
        } catch (error: Throwable) {
            hook.unhook()
            throw error
        }
    }

    private fun installEditorButtons(
        loader: ClassLoader,
        resources: Resources,
        modifier: Class<*>,
        then: Method,
        overlay: (Surface, Any) -> Any,
    ) {
        fun type(name: String) = DexSymbols.findClass(name, false, loader)
        val panel = "com.android.systemui.samsung.quicksetting.ui.panel."
        val button = type(panel + "SecQuickSettingHeaderKt").declaredMethods.single {
            it.name == "RoundedButton" && it.parameterCount == 7 && it.parameterTypes[0] == modifier
        }
        val tileBoxButton = type("com.android.systemui.samsung.quicksetting.ui.tilebox.QuickTileBoxSceneMainKt")
            .declaredMethods.single {
                it.name == "TileBoxDoneButton" && it.parameterCount == 5 && it.parameterTypes[0] == modifier
            }
        val editLabels = listOf("qs_customizer_settings", "quick_settings_done", "sec_quick_settings_done", "done")
            .map { resources.getIdentifier(it, "string", "com.android.systemui") }.filter { it != 0 }.toSet()
        val buttonShape = type("androidx.compose.foundation.shape.RoundedCornerShapeKt").getDeclaredMethod(
            "RoundedCornerShape-0680j_4", Float::class.javaPrimitiveType,
        ).invoke(null, 24f) ?: error("Editor button outline unavailable")
        val handles = mutableListOf<ModernHook.Handle>()
        try {
            for ((renderer, changedIndex) in listOf(button to 5, tileBoxButton to 4)) {
                ModernHook.deoptimize(renderer)
                handles += ModernHook.aroundMethod(renderer) { chain ->
                    val editorButton = (chain.getArg(1) as? Int)?.let(editLabels::contains) == true
                    if (renderer == button && !editorButton) {
                        return@aroundMethod chain.proceed()
                    }
                    val args = chain.args.toTypedArray()
                    args[0] = then.invoke(args[0], overlay(Surface.EDITOR, buttonShape))
                    // 呼び出し元のフラグを解除し、新しい修飾子を Compose に比較させる。
                    args[changedIndex] = (args[changedIndex] as Int) and 0b1110.inv()
                    chain.proceed(args)
                }
            }
            hooks += handles
            HookEntry.log("GLASS_QUICK_EDITOR_READY")
        } catch (error: Throwable) {
            handles.asReversed().forEach { it.unhook() }
            throw error
        }
    }

    private fun drawFrame(frame: Frame, strength: Int, dark: Boolean, surface: Surface, rim: Boolean) {
        try {
            val outline = frame.outline
            if (!rim && frame.screenX.isFinite() && frame.screenY.isFinite() && backdrop()?.draw(
                    frame.canvas, frame.screenX, frame.screenY, outline.left, outline.top, outline.right, outline.bottom,
                    outline.radii, strength, dark, material.tintFactor, opacity = strength * 0.01f,
                    outline = outline.path,
                ) == true) {
                if (refractedSurfaces.add(surface)) {
                    HookEntry.log("GLASS_QUICK_REFRACTION ${surface.name.lowercase()}")
                    report(surface, GlassSurfaceStage.REFRACTED)
                }
                return
            }
            material.drawSurface(
                frame.canvas, outline.left, outline.top, outline.right, outline.bottom, outline.radii,
                strength, dark, fill = !rim, rim = rim, glint = frame.light, profile = surface.profile,
            )
        } catch (error: Exception) {
            disable(surface, error)
        }
    }

    private fun report(surface: Surface, stage: GlassSurfaceStage) {
        val name = if (surface == Surface.EDITOR) GlassSystemCatalog.EDITOR
            else GlassSystemCatalog.QUICK_COMPOSE_PREFIX + surface.name.lowercase()
        onSurface(name, stage)
    }

    fun stateForReload() = callbacks.stateForReload()

    private fun releaseHooks() {
        for (handle in hooks.asReversed()) {
            runCatching { handle.unhook() }.onFailure {
                HookEntry.log("GLASS_QUICK_UNHOOK_FAILED ${it.javaClass.simpleName}")
            }
        }
        hooks.clear()
        registered.clear()
    }

    fun close() {
        releaseHooks()
        // フック解除後の純正処理で色を戻してから記録を破棄する。
        refreshVolumeIcons()
        synchronized(volumeIcons) { volumeIcons.clear() }
        callbacks.detach()
        invalidateDrawNodes()
        modifiers.clear()
    }

    fun refresh() {
        refreshVolumeIcons()
        invalidateDrawNodes()
    }

    fun invalidateDrawNodes() {
        val invalidate = invalidateDraw ?: return
        for (node in drawNodes.snapshotKeys()) {
            try {
                invalidate.invoke(null, node)
            } catch (_: ReflectiveOperationException) {
                drawNodes.remove(node)
            }
        }
    }

    private companion object {
        val COORDINATOR_MASK: Any = 4
        val ZERO_OFFSET: Any = 0L
    }
}
