package net.ryuya_dev.galaxyglass

import android.app.Dialog
import android.content.Context
import android.content.res.Resources
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.os.Bundle
import android.os.Handler
import android.provider.Settings
import android.view.Display
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.annotation.RequiresApi
import net.ryuya_dev.galaxyglass.compat.DexRuntimeCache
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.Executor
import kotlin.math.min

/** 旧版で継承した Dialog.onStop は他のダイアログと共有されるためフックしない。 */
internal fun resolveSoundAssistantStop(window: Class<out Dialog>): Method? =
    runCatching { window.getDeclaredMethod("onStop") }.getOrNull()

/** 音量コントロールの下にある標準の背景レイヤーに描画する。 */
@RequiresApi(33)
internal class GlassVolumePanel(
    private val app: Context,
    loader: ClassLoader,
    private val main: Handler,
    worker: Executor,
    private val material: GlassMaterial,
    private val pluginDiscovery: VolumePluginDiscovery?,
    private val strength: () -> Int,
    private val dark: (View) -> Boolean,
    private val refreshUnlock: () -> Unit,
    private val onDrawn: () -> Unit,
) {
    private enum class Role { COMPACT, EFFECT, DUAL, EXPANDED, AOSP }

    private val handles = mutableListOf<ModernHook.Handle>()
    private val panels = WeakHashMap<Dialog, Panel>()
    private var active: Panel? = null
    private val drawn = mutableSetOf<Role>()
    private val refracted = mutableSetOf<Role>()
    private val reportedWindows = mutableSetOf<String>()
    private val density = app.resources.displayMetrics.density
    private val backdrop by lazy {
        GlassPanelBackdrop(main, worker, density, ::invalidatePanels,
            GlassPanelBackdrop.VOLUME_WINDOW_TYPE, live = true, useDisplayBounds = true)
    }
    private val nativeIds = AnchorIds.read(app.resources, app.packageName, "volume_panel", "volume_panel_dual_view_background")
    private var reduceTransparency = reducedTransparency(app)
    private var transparency: ContentObserver? = null
    @Volatile private var retired = false

    init {
        try {
            installHooks {
                for ((name, expanded) in listOf("standard.VolumePanelWindow" to false, "expand.VolumePanelExpandWindow" to true)) {
                    val type = DexSymbols.findClass("com.android.systemui.volume.view.$name", false, loader)
                        .asSubclass(Dialog::class.java)
                    val onStop = type.getDeclaredMethod("onStop")
                    handles += watchStart(type, expanded, nativeIds)
                    handles += watchStop(onStop)
                }
            }
            runCatching {
                val root = app.resources.getIdentifier("volume_dialog_background", "id", app.packageName)
                installHooks {
                    handles += watchAospDialog(loader, root)
                    HookEntry.log("GLASS_VOLUME_AOSP_READY")
                }
            }.onFailure {
                HookEntry.log("GLASS_VOLUME_AOSP_UNAVAILABLE ${it.javaClass.simpleName}")
            }
            pluginDiscovery?.observe { context, pluginLoader ->
                if (!retired) worker.execute { prepareSoundAssistant(context, pluginLoader) }
            }
            val observer = object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) {
                    if (retired) return
                    reduceTransparency = reducedTransparency(app)
                    refresh()
                }
            }
            app.contentResolver.registerContentObserver(Settings.System.getUriFor(REDUCE_TRANSPARENCY), false, observer)
            transparency = observer
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    /** 退避と登録を直列化し、失敗時は今回の登録分だけを逆順に解除する。 */
    private inline fun installHooks(install: () -> Unit) {
        synchronized(handles) {
            if (retired) return
            val start = handles.size
            try {
                install()
            } catch (error: Throwable) {
                handles.subList(start, handles.size).releaseHooks()
                throw error
            }
        }
    }

    private data class AnchorIds(
        val compact: Int, val dual: Int, val expanded: Int, val stroke: Int, val effect: Int,
        val compactRadius: Float, val expandedRadius: Float,
    ) {
        companion object {
            fun read(resources: Resources, owner: String, prefix: String, dual: String): AnchorIds {
                fun id(name: String) = resources.getIdentifier(name, "id", owner).also {
                    check(it != 0) { "Missing volume view $name" }
                }
                fun radius(name: String) = resources.getIdentifier(name, "dimen", owner).let {
                    if (it != 0) resources.getDimension(it) else Float.NaN
                }
                return AnchorIds(id("volume_seekbar_background"), id(dual), id("${prefix}_expand_view_background"),
                    id("${prefix}_expand_view_background_stroke"), resources.getIdentifier("effect_render_view", "id", owner),
                    radius("volume_seekbar_radius"),
                    radius("${prefix}_expand_view_radius"))
            }
        }
    }

    private fun watchStart(type: Class<out Dialog>, expanded: Boolean, ids: AnchorIds): ModernHook.Handle {
        val method = type.getDeclaredMethod("onStart")
        ModernHook.deoptimize(method)
        return ModernHook.aroundMethod(method) { chain ->
            val result = chain.proceed()
            safely { show(chain.thisObject as Dialog, expanded, ids) }
            result
        }
    }

    private fun watchStop(method: Method) = ModernHook.aroundMethod(method) { chain ->
        safely { stop(chain.thisObject as Dialog) }
        chain.proceed()
    }

    private fun watchAospDialog(loader: ClassLoader, root: Int): ModernHook.Handle {
        check(root != 0)
        val type = DexSymbols.findClass("com.android.systemui.volume.dialog.VolumeDialog", false, loader)
            .asSubclass(Dialog::class.java)
        val create = type.getDeclaredMethod("onCreate", Bundle::class.java)
        ModernHook.deoptimize(create)
        return ModernHook.aroundMethod(create) { chain ->
            val result = chain.proceed()
            safely { show(chain.thisObject as Dialog, false, nativeIds, aospRoot = root) }
            result
        }
    }

    private fun prepareSoundAssistant(context: Context, loader: ClassLoader) {
        if (retired) return
        runCatching {
            val resources = context.resources
            val ids = AnchorIds.read(resources, SOUND_ASSISTANT, "volume_star", "volume_star_dual_view")
            val expandedLayout = resources.getIdentifier("volume_star_expand_view", "layout", SOUND_ASSISTANT)
            val expandedRoot = resources.getIdentifier("volume_star_expand_view", "id", SOUND_ASSISTANT)
            check(expandedLayout != 0 && expandedRoot != 0)
            val windows = DexRuntimeCache.query(context.applicationInfo.sourceDir, "volumestar-glass-v2") { bridge ->
                val standard = bridge.findClass {
                    matcher {
                        superClass(Dialog::class.java.name)
                        addUsingString("VolumeStarStandardWindow", StringMatchType.Equals)
                    }
                }.single().name
                val expanded = bridge.findClass {
                    matcher {
                        superClass(Dialog::class.java.name)
                        addMethod {
                            name("<init>")
                            usingNumbers(expandedLayout, expandedRoot)
                        }
                    }
                }.single().name
                mapOf("standard" to standard, "expanded" to expanded)
            }
            val standard = Class.forName(requireNotNull(windows["standard"]), false, loader).asSubclass(Dialog::class.java)
            val expanded = Class.forName(requireNotNull(windows["expanded"]), false, loader).asSubclass(Dialog::class.java)
            check(standard != expanded)
            main.post {
                runCatching {
                    installHooks {
                        handles += watchStart(standard, expanded = false, ids)
                        handles += watchStart(expanded, expanded = true, ids)
                        // 終了フックを登録できない場合も、従来どおりビューの切断時に片付ける。
                        for (window in listOf(standard, expanded)) {
                            val onStop = resolveSoundAssistantStop(window) ?: continue
                            runCatching { handles += watchStop(onStop) }.onFailure {
                                HookEntry.log("GLASS_SOUND_ASSISTANT_STOP_UNAVAILABLE ${window.name} ${it.javaClass.simpleName}")
                            }
                        }
                        if (ids.effect != 0) runCatching {
                            handles += watchSoundAssistantEffect(loader)
                        }.onFailure {
                            HookEntry.log("GLASS_VOLUME_EFFECT_UNAVAILABLE ${it.javaClass.simpleName}")
                        }
                        HookEntry.log("GLASS_SOUND_ASSISTANT_READY")
                    }
                }.onFailure { HookEntry.log("GLASS_SOUND_ASSISTANT_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}") }
            }
        }.onFailure { HookEntry.log("GLASS_SOUND_ASSISTANT_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}") }
    }

    private fun watchSoundAssistantEffect(loader: ClassLoader): ModernHook.Handle {
        val type = Class.forName("com.samsung.systemui.volumestar.extension.variation.effectbar.row.EffectRenderView",
            false, loader).asSubclass(View::class.java)
        val onDraw = type.getDeclaredMethod("onDraw", Canvas::class.java)
        ModernHook.deoptimize(onDraw)
        return ModernHook.aroundMethod(onDraw) { chain ->
            val result = chain.proceed()
            active?.drawEffect(chain.thisObject as View, chain.getArg(0) as Canvas)
            result
        }
    }

    private fun show(dialog: Dialog, expanded: Boolean, ids: AnchorIds, aospRoot: Int = 0) {
        if (retired) return
        val window = dialog.window ?: return
        if (window.attributes.type != GlassPanelBackdrop.VOLUME_WINDOW_TYPE ||
            window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) return
        panels[dialog]?.let {
            it.update()
            return
        }
        val decor = window.decorView
        val owner = WeakReference(dialog)
        val panel = Panel(decor, expanded, ids, aospRoot) { owner.get()?.let(::stop) }
        panels[dialog] = panel
        active = panel
        // Dialog.onStart はウィンドウの追加前に呼ばれるため、show() が終わってから処理する。
        main.post {
            if (retired || panels[dialog] !== panel || !dialog.isShowing) return@post
            safely {
                refreshUnlock()
                val name = dialog.javaClass.name
                if (reportedWindows.add(name)) HookEntry.log("GLASS_VOLUME_WINDOW_ATTACHED $name")
                panel.start(decor)
                panel.update()
            }
        }
    }

    private fun stop(dialog: Dialog) {
        val panel = panels.remove(dialog) ?: return
        if (active === panel) {
            active = null
            backdrop.clear()
        }
        panel.stop()
    }

    fun idleForHotReload() = panels.snapshotKeys().none(Dialog::isShowing)

    fun close() {
        synchronized(handles) {
            if (retired) return
            retired = true
            handles.releaseHooks()
        }
        try {
            transparency?.let { app.contentResolver.unregisterContentObserver(it) }
        } finally {
            transparency = null
            panels.snapshotKeys().forEach(::stop)
        }
    }

    fun refresh() {
        if (active != null && currentStrength() <= 0) backdrop.clear()
        panels.snapshotValues().forEach { panel -> safely { panel.update() } }
    }

    private fun invalidatePanels() = panels.snapshotValues().forEach { it.invalidate() }

    private fun currentStrength() = if (reduceTransparency) 0 else strength()

    private fun reducedTransparency(app: Context) =
        Settings.System.getInt(app.contentResolver, REDUCE_TRANSPARENCY, 0) != 0

    private fun safely(action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            HookEntry.log("GLASS_VOLUME_PANEL_ERROR ${error.javaClass.simpleName}")
        }
    }

    private inner class Panel(
        decor: View, private val expanded: Boolean, private val ids: AnchorIds,
        private val aospRoot: Int, onDetach: () -> Unit,
    ) {
        private val decorView = WeakReference(decor)
        private var observer: ViewTreeObserver? = null
        private var plate: Plate? = null
        private val layout = ViewTreeObserver.OnGlobalLayoutListener { safely { update() } }
        private val attach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = onDetach()
        }

        fun start(decor: View) {
            observer = decor.viewTreeObserver.also { it.addOnGlobalLayoutListener(layout) }
            decor.addOnAttachStateChangeListener(attach)
        }

        fun update() {
            val decor = decorView.get() ?: return
            if (currentStrength() <= 0 || !decor.isAttachedToWindow || decor.display?.displayId != Display.DEFAULT_DISPLAY) {
                restore()
                if (active === this) backdrop.clear()
                return
            }
            val (anchor, role) = findAnchor(decor)
            if (anchor == null || !anchor.isShown) {
                restore()
                if (active === this) backdrop.clear()
                return
            }
            if (plate?.matches(anchor, role) != true) {
                restore()
                val stock = if (role == Role.EFFECT) null else anchor.background
                val radius = when (role) {
                    Role.COMPACT -> ids.compactRadius
                    Role.EFFECT -> Float.NaN
                    Role.AOSP -> 24f * density
                    else -> ids.expandedRadius
                }
                val wrapper = Plate(anchor, stock, role, radius)
                plate = wrapper
                if (role != Role.EFFECT) {
                    anchor.background = wrapper
                    stock?.callback = wrapper
                }
            }
            if (active === this && role != Role.AOSP) backdrop.observe(anchor, true)
            invalidate()
        }

        private fun findAnchor(decor: View): Pair<View?, Role> {
            if (aospRoot != 0) return decor.findViewById<View>(aospRoot) to Role.AOSP
            if (expanded) {
                val background = decor.findViewById<View>(ids.expanded)
                return background?.findViewById<View>(ids.stroke) to Role.EXPANDED
            }
            val dual = decor.findViewById<View>(ids.dual)
            if (dual?.isShown == true) return dual.findViewById<View>(ids.stroke) to Role.DUAL
            if (ids.effect != 0) {
                val effect = decor.findViewById<View>(ids.effect)
                if (effect?.isShown == true) return effect to Role.EFFECT
            }
            return decor.findViewById<View>(ids.compact) to Role.COMPACT
        }

        fun invalidate() = plate?.invalidatePlate()

        fun drawEffect(target: View, canvas: Canvas) {
            val effect = plate?.takeIf { it.matches(target, Role.EFFECT) } ?: return
            effect.setBounds(0, 0, target.width, target.height)
            effect.draw(canvas)
        }

        fun stop() {
            observer?.takeIf(ViewTreeObserver::isAlive)?.removeOnGlobalLayoutListener(layout)
            observer = null
            decorView.get()?.removeOnAttachStateChangeListener(attach)
            restore()
        }

        private fun restore() {
            plate?.restore()
            plate = null
        }
    }

    private inner class Plate(
        view: View, private val stock: Drawable?, private val role: Role, private val fallbackRadius: Float,
    ) : DrawableWrapper(stock) {
        private val view = WeakReference(view)
        private val radii = FloatArray(8)
        private val outline = Outline()
        private val visibleBounds = Rect()
        private val localToScreen = Matrix()
        private val screenToLocal = Matrix()

        fun matches(target: View, role: Role) = view.get() === target && this.role == role &&
            (role == Role.EFFECT || target.background === this)

        fun invalidatePlate() {
            if (role == Role.EFFECT) view.get()?.postInvalidateOnAnimation() else invalidateSelf()
        }

        fun restore() {
            view.get()?.takeIf { it.background === this }?.background = stock
        }

        override fun draw(canvas: Canvas) {
            val target = view.get()
            val power = currentStrength()
            if (target == null || power <= 0 || !canvas.isHardwareAccelerated || bounds.isEmpty) {
                super.draw(canvas)
                return
            }
            // 通常表示では標準のトラックを残す。横長の表示では縁取りの下に既にぼかしがある。
            if (role == Role.COMPACT || role == Role.AOSP) super.draw(canvas)
            outline.setEmpty()
            stock?.getOutline(outline)
            if (!outline.getRect(visibleBounds) || visibleBounds.isEmpty) visibleBounds.set(bounds)
            val halfMinorSide = min(visibleBounds.width(), visibleBounds.height()) / 2f
            val nativeRadius = outline.radius.takeIf { it > 0f || (it == 0f && role != Role.AOSP) } ?: fallbackRadius
            val radius = if (nativeRadius.isFinite()) min(nativeRadius, halfMinorSide) else halfMinorSide
            radii.fill(radius)
            val night = dark(target)
            val left = visibleBounds.left.toFloat()
            val top = visibleBounds.top.toFloat()
            val right = visibleBounds.right.toFloat()
            val bottom = visibleBounds.bottom.toFloat()
            localToScreen.reset()
            target.transformMatrixToGlobal(localToScreen)
            val bent = role != Role.AOSP && localToScreen.invert(screenToLocal) && backdrop.draw(canvas, 0f, 0f,
                left, top, right, bottom, radii, power, night, material.tintFactor, power * 0.014f, screenToLocal)
            material.drawSurface(canvas, left, top, right, bottom, radii, power, night,
                fill = !bent, rim = true, profile = GlassMaterial.Profile.VOLUME)
            if (drawn.add(role)) HookEntry.log("GLASS_VOLUME_PANEL_DRAWN ${role.name}")
            if (bent && refracted.add(role)) HookEntry.log("GLASS_VOLUME_PANEL_REFRACTION ${role.name}")
            onDrawn()
        }
    }

    private companion object {
        const val REDUCE_TRANSPARENCY = "accessibility_reduce_transparency"
    }
}
