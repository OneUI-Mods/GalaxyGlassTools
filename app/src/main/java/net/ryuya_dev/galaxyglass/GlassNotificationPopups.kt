package net.ryuya_dev.galaxyglass

import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.os.Handler
import android.os.PowerManager
import android.view.View
import androidx.annotation.RequiresApi
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.Executor
import kotlin.math.min

internal fun resolveScreenOnField(type: Class<*>): Field? =
    runCatching { type.getField("mIsScreenOn") }.getOrNull()

/** 親の View で宣言されたメソッドは全画面に影響するため対象にしない。 */
internal fun resolveMorphDetach(type: Class<*>): Method? =
    runCatching { type.getDeclaredMethod("onDetachedFromWindow") }.getOrNull()

/** 表示中の一枚だけを弱参照で追跡し、標準の解除フックがない場合だけ個別に監視する。 */
internal class MorphAttachment(private val detached: (View) -> Unit) : View.OnAttachStateChangeListener {
    private var current = WeakReference<View>(null)
    private var listening = false

    fun get(): View? = current.get()

    fun attach(view: View, listen: Boolean) {
        if (get() === view && listening == listen) return
        clear()
        current = WeakReference(view)
        listening = listen
        if (listen) view.addOnAttachStateChangeListener(this)
    }

    fun clear() {
        val view = current.get()
        current.clear()
        if (listening) view?.removeOnAttachStateChangeListener(this)
        listening = false
    }

    override fun onViewAttachedToWindow(view: View) = Unit

    override fun onViewDetachedFromWindow(view: View) {
        if (listening && get() === view) {
            runCatching { detached(view) }.onFailure {
                HookEntry.log("GLASS_BRIEF_DETACH_FAILED ${it.javaClass.simpleName}")
            }
        }
    }
}

/** 通知行の取得と退場監視をまとめて検証し、不完全な契約では描画時の判定に任せる。 */
internal class HeadsUpLifecycle private constructor(
    val setters: List<Method>,
    private val entry: Field,
    private val row: Field,
) {
    val pinned = row.type.getMethod("isPinned")
    val leaving = row.type.getMethod("isHeadsUpAnimatingAway")
    val setLeaving = row.type.getMethod("setHeadsUpAnimatingAway", Boolean::class.javaPrimitiveType)

    fun rowAfterPin(method: Method, receiver: Any): Any? {
        // 派生クラスから親の実装が呼ばれても、最も派生したメソッドの完了時に一度だけ反映する。
        if (setters.firstOrNull { it.declaringClass.isInstance(receiver) } != method) return null
        return runCatching { entry.get(receiver)?.let(row::get) }.getOrNull()
    }

    companion object {
        private const val STATUS = "com.android.systemui.statusbar."

        fun resolve(find: (String) -> Class<*>): HeadsUpLifecycle? {
            fun bind(type: Class<*>, setter: Method, base: Method? = null) = runCatching {
                val entry = type.getField("mEntry")
                HeadsUpLifecycle(listOfNotNull(setter, base), entry, entry.type.getField("row"))
            }.getOrNull()

            // 新しい実装の引数には int と PinnedStatus の両方がある。状態は処理後の行から読む。
            val modern = runCatching {
                val type = find(STATUS + "notification.headsup.HeadsUpManagerImpl\$HeadsUpEntry")
                val setter = type.declaredMethods.single {
                    it.name == "setRowPinnedStatus" && it.parameterCount == 1 &&
                        !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers)
                }
                bind(type, setter)
            }.getOrNull()
            if (modern != null) return modern

            fun legacy(name: String) = runCatching {
                find(STATUS + name).getDeclaredMethod("setRowPinned", Boolean::class.javaPrimitiveType)
                    .takeUnless { Modifier.isStatic(it.modifiers) || Modifier.isAbstract(it.modifiers) }
            }.getOrNull()
            val base = legacy("policy.BaseHeadsUpManager\$HeadsUpEntry")
            val phone = legacy("phone.HeadsUpManagerPhone\$HeadsUpEntryPhone")
            if (phone != null) {
                val parent = base?.takeIf { it.declaringClass.isAssignableFrom(phone.declaringClass) }
                bind(phone.declaringClass, phone, parent)?.let { return it }
            }
            return base?.let { bind(it.declaringClass, it) }
        }
    }
}

@RequiresApi(33)
internal class GlassNotificationPopups(
    loader: ClassLoader,
    private val main: Handler,
    worker: Executor,
    density: Float,
    private val appearance: () -> GlassAppearance,
    private val refreshUnlock: () -> Unit,
    private val dark: () -> Boolean,
    private val material: GlassMaterial,
    private val briefOnly: Boolean,
) {
    private val detailed = WeakHashMap<View, Unit>()
    private val handles = mutableListOf<ModernHook.Handle>()
    private val detached = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = releaseDetailed(view)
    }
    private val detailedBackdrop by lazy { GlassPanelBackdrop(main, worker, density, ::refreshDetailed) }
    private val briefBackdrop by lazy {
        GlassPanelBackdrop(main, worker, density, ::refreshBrief, GlassPanelBackdrop.BRIEF_POPUP_WINDOW_TYPE)
    }
    private var shownBrief: BriefView? = null
    private val morph = MorphAttachment(::releaseBrief)
    private var brief = WeakReference<BriefBackground>(null)
    private var listenForDetach = false
    private var retired = false
    private var briefDrawn = false
    private var briefRefracted = false

    init {
        if (briefOnly) {
            runCatching { installBrief(loader) }
                .onSuccess { HookEntry.log("GLASS_BRIEF_HOST_READY") }
                .onFailure { HookEntry.log("GLASS_BRIEF_POPUP_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}") }
        } else {
            runCatching { installDetailedLifecycle(loader) }.onFailure {
                HookEntry.log("GLASS_DETAILED_POPUP_LIFECYCLE_UNAVAILABLE ${it.javaClass.simpleName}")
            }
        }
    }

    fun detailedSurface(row: View): GlassPanelBackdrop {
        if (!detailed.containsKey(row) && row.isAttachedToWindow) {
            detailed[row] = Unit
            row.addOnAttachStateChangeListener(detached)
        }
        detailedBackdrop.observe(row, row.isAttachedToWindow)
        return detailedBackdrop
    }

    private fun releaseDetailed(row: View) {
        if (detailed.remove(row) != null) row.removeOnAttachStateChangeListener(detached)
        if (detailed.isEmpty()) detailedBackdrop.clear()
    }

    fun idleForHotReload(): Boolean = shownBrief?.view?.get()?.isShown != true && detailed.isEmpty()

    fun close() {
        if (retired) return
        retired = true
        handles.releaseHooks()
        shownBrief = null
        clearBrief()
        for (view in detailed.snapshotKeys()) releaseDetailed(view)
    }

    fun refresh() {
        if (retired) return
        if (briefOnly) {
            if (enabled()) {
                shownBrief?.takeIf { it.view.get()?.isAttachedToWindow == true }?.let(::applyBrief)
                refreshBrief()
            } else {
                clearBrief()
            }
            return
        }
        if (!enabled()) {
            val active = detailed.snapshotKeys()
            active.forEach(::releaseDetailed)
            active.forEach(View::postInvalidateOnAnimation)
        } else {
            refreshDetailed()
        }
    }

    private fun enabled(): Boolean = appearance().let { it.notifications && it.strength > 0 }

    private fun refreshDetailed() {
        detailed.snapshotKeys().forEach(View::postInvalidateOnAnimation)
    }

    private fun refreshBrief() {
        brief.get()?.invalidateSelf()
    }

    private fun installDetailedLifecycle(loader: ClassLoader) {
        val lifecycle = HeadsUpLifecycle.resolve { DexSymbols.findClass(it, false, loader) } ?: return
        if (!View::class.java.isAssignableFrom(lifecycle.setLeaving.declaringClass)) return

        fun finishIfIdle(view: View) {
            if (retired || !detailed.containsKey(view)) return
            val idle = runCatching {
                lifecycle.pinned.invoke(view) == false && lifecycle.leaving.invoke(view) == false
            }.getOrDefault(false)
            if (idle) {
                releaseDetailed(view)
                view.postInvalidateOnAnimation()
            }
        }

        try {
            for (setPinned in lifecycle.setters) {
                ModernHook.deoptimize(setPinned)
                handles += ModernHook.aroundMethod(setPinned) { chain ->
                    val result = chain.proceed()
                    if (retired) return@aroundMethod result
                    val view = lifecycle.rowAfterPin(setPinned, chain.thisObject) as? View ?: return@aroundMethod result
                    if (lifecycle.pinned.invoke(view) == true) {
                        refreshUnlock()
                        if (enabled()) detailedSurface(view)
                    } else if (detailed.containsKey(view)) main.post { finishIfIdle(view) }
                    result
                }
            }
            ModernHook.deoptimize(lifecycle.setLeaving)
            handles += ModernHook.aroundMethod(lifecycle.setLeaving) { chain ->
                val result = chain.proceed()
                finishIfIdle(chain.thisObject as View)
                result
            }
        } catch (error: Throwable) {
            handles.releaseHooks()
            throw error
        }
    }

    private fun installBrief(loader: ClassLoader) {
        val type = Class.forName("com.android.systemui.edgelighting.effect.view.MorphView", false, loader)
        val rootLayout = type.getField("mToastRootLayout")
        val screenOn = resolveScreenOnField(type)
        val show = type.getMethod("show")
        val setAlpha = type.getMethod("setAlpha", Float::class.javaPrimitiveType)
        val detach = resolveMorphDetach(type)
        listenForDetach = detach == null

        try {
            for (method in listOfNotNull(type.getMethod("initialize"), type.getMethod("reset"), detach)) {
                ModernHook.deoptimize(method)
                handles += ModernHook.aroundMethod(method) { chain ->
                    releaseBrief(chain.thisObject as View)
                    chain.proceed()
                }
            }
            ModernHook.deoptimize(show)
            handles += ModernHook.aroundMethod(show) { chain ->
                val result = chain.proceed()
                if (retired) return@aroundMethod result
                val view = chain.thisObject as View
                val interactive = if (screenOn != null) screenOn.getBoolean(view) else runCatching {
                    view.context.getSystemService(PowerManager::class.java)?.isInteractive == true
                }.getOrDefault(false)
                if (interactive) {
                    refreshUnlock()
                    val root = rootLayout.get(view) as? View
                    if (root != null) {
                        val shown = BriefView(WeakReference(view), WeakReference(root))
                        shownBrief = shown
                        if (enabled()) applyBrief(shown)
                    }
                }
                result
            }
            handles += ModernHook.aroundMethod(setAlpha) { chain ->
                val result = chain.proceed()
                if (morph.get() === chain.thisObject) refreshBrief()
                result
            }
        } catch (error: Throwable) {
            handles.releaseHooks()
            throw error
        }
    }

    private class BriefView(val view: WeakReference<View>, val root: WeakReference<View>)

    private fun applyBrief(shown: BriefView) {
        val view = shown.view.get() ?: return
        val root = shown.root.get() ?: return
        if (morph.get() === view && root.background === brief.get()) return
        clearBrief()
        val stock = root.background ?: return
        val wrapper = BriefBackground(root, stock)
        morph.attach(view, listenForDetach)
        brief = WeakReference(wrapper)
        root.background = wrapper
        stock.callback = wrapper
        if (root.isAttachedToWindow) briefBackdrop.observe(root, true)
    }

    private fun releaseBrief(view: View) {
        if (shownBrief?.view?.get() === view) shownBrief = null
        if (morph.get() === view) clearBrief()
    }

    private fun clearBrief() {
        val previous = brief.get()
        val view = morph.get()
        morph.clear()
        brief.clear()
        try {
            previous?.restore()
        } finally {
            if (view != null || previous != null) briefBackdrop.clear()
        }
    }

    private inner class BriefBackground(view: View, private val stock: Drawable) : DrawableWrapper(stock) {
        private val view = WeakReference(view)
        private val location = IntArray(2)
        private val radii = FloatArray(8)
        private val outline = Outline()

        fun restore() {
            releasePlateCallback(stock, this)
            view.get()?.takeIf { it.background === this }?.background = stock
        }

        override fun draw(canvas: Canvas) {
            super.draw(canvas)
            val target = view.get() ?: return
            val config = appearance()
            if (!config.notifications || config.strength <= 0 || !canvas.isHardwareAccelerated || bounds.isEmpty) return
            briefBackdrop.observe(target, target.isAttachedToWindow)
            target.getLocationOnScreen(location)
            stock.getOutline(outline)
            val cornerLimit = min(bounds.width(), bounds.height()) / 2f
            val radius = outline.radius.let { if (it > 0f) min(it, cornerLimit) else cornerLimit }
            radii.fill(radius)
            val night = dark()
            val left = bounds.left.toFloat()
            val top = bounds.top.toFloat()
            val right = bounds.right.toFloat()
            val bottom = bounds.bottom.toFloat()
            val refracted = briefBackdrop.draw(canvas, location[0].toFloat(), location[1].toFloat(),
                left, top, right, bottom, radii, config.strength, night, material.tintFactor, config.strength * 0.0105f)
            material.drawSurface(canvas, left, top, right, bottom, radii, config.strength, night,
                fill = !refracted, rim = true, profile = GlassMaterial.Profile.NOTIFICATION)
            if (!briefDrawn) {
                briefDrawn = true
                HookEntry.log("GLASS_BRIEF_POPUP_DRAWN")
            }
            if (refracted && !briefRefracted) {
                briefRefracted = true
                HookEntry.log("GLASS_BRIEF_POPUP_REFRACTION")
            }
        }
    }
}
