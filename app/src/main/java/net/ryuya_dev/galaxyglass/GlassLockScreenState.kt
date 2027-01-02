package net.ryuya_dev.galaxyglass

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.provider.Settings
import net.ryuya_dev.galaxyglass.compat.DexSymbols

/** 共有ハンドラ上で、この世代のロック画面に属する更新だけをまとめて破棄する。 */
internal class LockScreenUpdates(private val main: Handler, changed: () -> Unit) {
    @Volatile var retired = false
        private set
    private val dispatchChanged = Runnable { if (!retired) changed() }

    fun post(action: () -> Unit) {
        if (!retired) main.postDelayed({ if (!retired) action() }, this, 0L)
    }

    fun notifyChanged() {
        if (retired) return
        main.removeCallbacks(dispatchChanged)
        main.postDelayed(dispatchChanged, this, 0L)
    }

    fun close() {
        if (retired) return
        retired = true
        main.removeCallbacksAndMessages(this)
    }
}

/** SystemUI のウィンドウ状態から、操作可能な通常のロック画面を判定する。 */
internal class GlassLockScreenState(
    context: Context,
    loader: ClassLoader,
    main: Handler,
    changed: () -> Unit,
) {
    private val updates = LockScreenUpdates(main, changed)
    private val retired get() = updates.retired
    private var showing = false
    private var observedWindowState = false
    private var interactive = false
    private val resolver = context.contentResolver
    private var reduceTransparency = Settings.System.getInt(resolver, REDUCE_TRANSPARENCY, 0) != 0
    val visible: Boolean get() = !retired && showing && interactive && !reduceTransparency

    private var transparency: ContentObserver? = null
    private val windowHook: ModernHook.Handle

    fun close() {
        if (retired) return
        updates.close()
        runCatching { windowHook.unhook() }
            .onFailure { HookEntry.log("GLASS_LOCK_SCREEN_UNHOOK_FAILED ${it.javaClass.simpleName}") }
        transparency?.let { resolver.unregisterContentObserver(it) }
        transparency = null
    }

    init {
        val owner = DexSymbols.findClass("com.android.systemui.shade.NotificationShadeWindowControllerImpl", false, loader)
        val state = DexSymbols.findClass("com.android.systemui.shade.NotificationShadeWindowState", false, loader)
        val showingField = state.getField("keyguardShowing")
        val barState = state.getField("statusBarState")
        val hiddenWhen = listOf(
            "keyguardOccluded", "bouncerShowing", "keyguardNeedsInput", "dozing", "dreaming",
            "keyguardGoingAway", "keyguardFadingAway", "qsExpanded", "communalVisible", "isSwitchingUsers", "securedWindow",
        ).map(state::getField)
        fun isShowing(current: Any): Boolean =
            showingField.getBoolean(current) && barState.getInt(current) == KEYGUARD &&
                hiddenWhen.none { it.getBoolean(current) }
        val applyWindow = owner.getDeclaredMethod("apply", state)
        windowHook = ModernHook.aroundMethod(applyWindow) { chain ->
            val result = chain.proceed()
            if (retired) return@aroundMethod result
            val next = isShowing(requireNotNull(chain.getArg(0)))
            if (main.looper.isCurrentThread) observe(next) else updates.post { observe(next) }
            result
        }
        // 初期化時に既にロック画面が開いている場合も現在の状態を取り込む。
        updates.post {
            if (!observedWindowState) runCatching {
                val dependency = DexSymbols.findClass("com.android.systemui.Dependency", false, loader)
                val instance = dependency.getField("sDependency").get(null) ?: return@runCatching
                val shadeType = DexSymbols.findClass("com.android.systemui.shade.ShadeController", false, loader)
                val shade = dependency.getMethod("getDependencyInner", Any::class.java)
                    .invoke(instance, shadeType) ?: return@runCatching
                val controller = shade.javaClass.getField("mNotificationShadeWindowController").get(shade)
                if (owner.isInstance(controller) && !observedWindowState) {
                    val current = owner.getField("mCurrentState").get(controller) ?: return@runCatching
                    observe(isShowing(current))
                }
            }.onFailure { HookEntry.log("GLASS_LOCK_SCREEN_INITIAL_STATE_UNAVAILABLE ${it.javaClass.simpleName}") }
        }
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                if (retired) return
                val wasVisible = visible
                reduceTransparency = Settings.System.getInt(resolver, REDUCE_TRANSPARENCY, 0) != 0
                if (wasVisible != visible) updates.notifyChanged()
            }
        }
        try {
            resolver.registerContentObserver(Settings.System.getUriFor(REDUCE_TRANSPARENCY), false, observer)
            transparency = observer
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    fun setInteractive(value: Boolean) {
        if (retired) return
        val wasVisible = visible
        interactive = value
        if (wasVisible != visible) updates.notifyChanged()
    }

    private fun setShowing(value: Boolean) {
        val wasVisible = visible
        showing = value
        if (wasVisible != visible) updates.notifyChanged()
    }

    private fun observe(value: Boolean) {
        if (retired) return
        observedWindowState = true
        setShowing(value)
    }

    private companion object {
        const val KEYGUARD = 1
        const val REDUCE_TRANSPARENCY = "accessibility_reduce_transparency"
    }
}
