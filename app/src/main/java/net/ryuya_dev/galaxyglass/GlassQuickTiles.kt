package net.ryuya_dev.galaxyglass

import android.graphics.Canvas
import android.content.res.Resources
import androidx.annotation.RequiresApi
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.Bindings
import java.lang.reflect.Method
import java.lang.reflect.Modifier as JvmModifier
import java.lang.reflect.InvocationHandler
import java.util.WeakHashMap

/** 標準の背景だけを調整し、タイル名とアイコンの描画は Samsung に任せる。 */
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
        val locate = drawNode?.let {
            runCatching {
                val node = type("androidx.compose.ui.node.DelegatableNode")
                val coordinator = type("androidx.compose.ui.node.DelegatableNodeKt")
                    .getMethod("requireCoordinator-64DMado", node, Int::class.javaPrimitiveType)
                val position = coordinator.returnType.getMethod("localToScreen-MK-Hz9U", Long::class.javaPrimitiveType)
                val location: (Any) -> Long = { target -> position.invoke(coordinator.invoke(null, target, 4), 0L) as Long }
                location
            }.getOrNull()
        }
        val draw = type("androidx.compose.ui.draw.DrawModifierKt").getMethod("drawWithContent", modifier, function)

        fun overlayDraw(surface: Surface, nativeShape: Any): InvocationHandler {
            var lastSize: Size? = null
            var geometry: GlassQuickOutline.Geometry? = null

            fun frame(nativeScope: Any): Frame? {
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
                val node = drawNode?.get(nativeScope)
                val position = node?.let { runCatching { locate?.invoke(it) }.getOrNull() }
                val screenX = position?.let { Float.fromBits((it ushr 32).toInt()) } ?: Float.NaN
                val screenY = position?.let { Float.fromBits(it.toInt()) } ?: Float.NaN
                val light = if (screenX.isFinite() && screenY.isFinite()) {
                    touch?.onSurface(screenX, screenY, width, height, density)
                } else null
                return Frame(canvas, shape, light, screenX, screenY)
            }

            return InvocationHandler { proxy, called, args ->
                when (called.name) {
                    invoke.name -> {
                        val nativeScope = requireNotNull(args?.firstOrNull())
                        if (invalidateDraw != null) drawNode.get(nativeScope)?.let { drawNodes[it] = Unit }
                        val strength = strength(surface)
                        val mode = dark()
                        val frame = if (strength > 0) {
                            try { frame(nativeScope) } catch (error: Exception) {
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
                    it.parameterTypes[0] == modifier && it.parameterTypes[5] == rounded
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
            val level = strength(surface)
            drawingSurface.remove()
            try {
                if (level > 0 && stock and 0xffffffffL == 0L) {
                    val reduction = when (surface) {
                        Surface.CARD, Surface.SIM_BAR, Surface.EMPTY_MEDIA, Surface.CONTROL_BAR -> .70f
                        Surface.EDITOR, Surface.PANEL_SETTINGS, Surface.PANEL_SUBMENU -> .45f
                        Surface.PRIVACY_PANEL -> .24f
                        else -> .55f
                    }
                    val alpha = ((stock ushr 56) * (1f - reduction * level / 100f)).toLong()
                    color.setLong(node, stock and 0x00ffffffffffffffL or (alpha shl 56))
                }
                chain.proceed()
            } finally {
                color.setLong(node, stock)
                drawingSurface.set(surface)
            }
        }
        hooks += ModernHook.aroundMethod(clip) { chain ->
            val result = chain.proceed()
            val pass = active.get() ?: return@aroundMethod result
            val nativeShape = chain.args[1]
            if (pass.bound || !rounded.isInstance(nativeShape)) return@aroundMethod result
            when (pass.renderer.mode) {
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
                pass.boxShape = chain.args[5]
                try {
                    chain.proceed()
                } finally {
                    pass.boxShape = null
                }
            }
            ModernHook.deoptimize(box)
        }
        hooks += ModernHook.aroundMethod(fill) { chain ->
            val pass = active.get() ?: return@aroundMethod chain.proceed()
            if (pass.bound) return@aroundMethod chain.proceed()
            val shapeArg = chain.args[2]
            val stock = chain.args[1] as Long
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
                    shapeArg === rectangle && chain.args[0] === pass.clipModifier
                }
                else -> null
            } ?: return@aroundMethod chain.proceed()
            pass.bound = true
            val args = chain.args.toTypedArray()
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

        fun register(dex: Bindings?, options: GlassAppearance?) {
            val qs = "com.android.systemui.samsung.quicksetting.ui."
            val tiles = qs + "tiles."
            val media = qs + "media.components."
            val panel = qs + "panel."
            val settings = qs + "settings."
            val details = qs + "details."
            // 合成ラムダクラス（$$ExternalSyntheticLambda*）はハードコード番号へ無条件フォールバックせず、
            // DexKit で構造解決できた場合のみ登録する。マングル済みメソッドは接頭辞＋契約検証（single）で解決する。
            val renderers = listOfNotNull(
                Renderer(Surface.CARD, tiles + "IconTextTileBackgroundKt", "IconTextTileBackground",
                    boxMode, if (box != null) 4 else 3),
                Renderer(Surface.GRID, tiles + "QuickTileBoxKt", "QuickTileBox", PlateMode.CLIP, 5),
                Renderer(Surface.SLIDER, tiles + "IconProgressBarWithTileKt", dex?.sliderMethodName ?: "IconProgressBarWithTile-", PlateMode.CLIP),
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
                        (renderer.parameters == null || it.parameterCount == renderer.parameters)
                }
                if (method in registered) return@runCatching
                val isPrivacyPanel = if (renderer.surface == Surface.DETAIL_PANEL) {
                    privacyPanelMatcher(method)
                } else null
                ModernHook.deoptimize(method)
                hooks += ModernHook.aroundMethod(method) { chain ->
                    val previous = active.get()
                    val surface = if (isPrivacyPanel?.invoke(chain.args.getOrNull(2)) == true) {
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
                    val editorButton = (chain.args[1] as? Int)?.let(editLabels::contains) == true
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
        callbacks.detach()
        refresh()
        modifiers.clear()
    }

    fun refresh() {
        val invalidate = invalidateDraw ?: return
        for (node in drawNodes.snapshotKeys()) {
            try {
                invalidate.invoke(null, node)
            } catch (_: ReflectiveOperationException) {
                drawNodes.remove(node)
            }
        }
    }
}
