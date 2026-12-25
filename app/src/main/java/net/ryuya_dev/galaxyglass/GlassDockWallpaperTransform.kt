package net.ryuya_dev.galaxyglass

import android.animation.Animator
import android.app.Application
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.libxposed.api.XposedInterface
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.lang.reflect.Method
import kotlin.math.abs

internal data class BackdropTransform(
    val scale: Float = 1f,
    val translateX: Float = 0f,
    val translateY: Float = 0f,
)

internal data class DockSample(
    val leftInSource: Float,
    val topInSource: Float,
    val screenScaleX: Float,
    val screenScaleY: Float,
)

internal object GlassDockWallpaperTransform {
    val IDENTITY = BackdropTransform()

    fun normalizedScale(scale: Float): Float =
        if (scale.isFinite() && scale > 0f && abs(scale - 1f) > 0.0005f) scale else 1f

    /** ホームが壁紙のリーシュに適用する中心基準の拡大縮小を画面座標で表す。 */
    fun computeWallpaperTransform(scale: Float, width: Int, height: Int): BackdropTransform {
        if (width <= 0 || height <= 0 || normalizedScale(scale) == 1f) return IDENTITY
        return BackdropTransform(scale, width * 0.5f * (1f - scale), height * 0.5f * (1f - scale))
    }

    /** 画面座標をリーシュ変換前の壁紙に戻してから、切り出し領域の原点を引く。 */
    fun mapDockSample(
        dockLeft: Float, dockTop: Float, dockWidth: Float, dockHeight: Float,
        physicalWidth: Float, physicalHeight: Float, cropLeft: Int, cropTop: Int,
        wallpaper: BackdropTransform,
    ): DockSample {
        val scaleX = physicalWidth / dockWidth
        val scaleY = physicalHeight / dockHeight
        if (wallpaper == IDENTITY) {
            return DockSample(dockLeft - cropLeft, dockTop - cropTop, scaleX, scaleY)
        }
        return DockSample(
            (dockLeft - wallpaper.translateX) / wallpaper.scale - cropLeft,
            (dockTop - wallpaper.translateY) / wallpaper.scale - cropTop,
            scaleX / wallpaper.scale, scaleY / wallpaper.scale,
        )
    }
}

/** 個々のアニメーターの終了と、壁紙リーシュの破棄を区別して倍率を管理する。 */
internal class GlassDockWallpaperState(private val uptimeMillis: () -> Long) {
    var scale = 1f
        private set
    var paused = false
        private set
    val animating get() = scale != 1f && !paused
    var timeoutAtMs: Long? = null
        private set

    fun onScale(scale: Float) {
        this.scale = GlassDockWallpaperTransform.normalizedScale(scale)
        if (this.scale == 1f) paused = false
        // 同じ倍率の通知でも、壁紙の更新が続いている間は期限を延ばす。
        updateTimeout()
    }

    fun onPause() {
        paused = true
        timeoutAtMs = null
    }

    fun onResume() {
        paused = false
        updateTimeout()
    }

    fun onSurfaceDestroyed() {
        paused = false
        scale = 1f
        timeoutAtMs = null
    }

    fun onEnd(isOpen: Boolean) {
        if (!isOpen) onSurfaceDestroyed()
    }

    fun onTimeout() {
        if (!paused) onSurfaceDestroyed()
    }

    private fun updateTimeout() {
        timeoutAtMs = if (!paused && scale != 1f) uptimeMillis() + SAFETY_TIMEOUT_MS else null
    }

    private companion object {
        const val SAFETY_TIMEOUT_MS = 2_500L
    }
}

/** ホームの壁紙倍率だけを観測する。対応するメソッドがない場合は等倍を維持する。 */
internal class GlassDockWallpaperMonitor(
    loader: ClassLoader,
    private val main: Handler,
    private val changed: (Float, Boolean) -> Unit,
) {
    private val hooks = mutableListOf<ModernHook.Handle>()
    private val state = GlassDockWallpaperState(SystemClock::uptimeMillis)
    private var closed = false
    val currentScale get() = state.scale
    val animating get() = state.animating
    private val reset = Runnable { publish { onTimeout() } }

    init {
        if (Application.getProcessName() == GlassTargets.LAUNCHER) {
            runCatching { install(loader) }
                .onSuccess { HookEntry.log("GLASS_DOCK_WALLPAPER_MONITOR_READY hooks=${hooks.size}") }
                .onFailure { error ->
                    close()
                    HookEntry.log("GLASS_DOCK_WALLPAPER_MONITOR_UNAVAILABLE ${error.javaClass.simpleName}")
                }
        }
    }

    private fun install(loader: ClassLoader) {
        val animator = DexSymbols.findClass(ANIMATOR, loader)
        val transaction = DexSymbols.findClass("com.honeyspace.transition.utils.SurfaceTransaction", loader)
        val scaleMethod = animator.getDeclaredMethod(
            "setWallpaperScale", transaction, Float::class.javaPrimitiveType, Rect::class.java,
        )
        check(scaleMethod.returnType == Void.TYPE)
        // OneUIHomeTweaks が元の処理を置き換える前に引数を読み、呼び出しはそのまま渡す。
        hooks += ModernHook.hookMethod(scaleMethod, object : ModernHook.Callback() {
            override fun beforeHookedMethod(param: ModernHook.Param) {
                val scale = param.args[1] as? Float ?: return
                dispatch { onScale(scale) }
            }
        }, priority = OBSERVER_PRIORITY)

        // 開閉の反転時も古いアニメーターの終了通知が届くため、リーシュの破棄を直接観測する。
        runCatching {
            observeAfter(animator.getDeclaredMethod("destroyWallpaperSurface")) { dispatch { onSurfaceDestroyed() } }
        }
        runCatching {
            val listener = DexSymbols.findClass("$ANIMATOR\$startWallpaperAnimationIfNeeded\$1", loader)
            observeAfter(listener.getDeclaredMethod("onAnimationCancelled")) { dispatch { onSurfaceDestroyed() } }
        }
        runCatching {
            val isOpen = animator.getDeclaredField("isOpen").apply { isAccessible = true }
            observeAfter(animator.getDeclaredMethod("end")) { param ->
                if (runCatching { isOpen.getBoolean(param.thisObject) }.getOrNull() == false) {
                    dispatch { onEnd(isOpen = false) }
                }
            }
        }
        runCatching {
            observeAfter(animator.getDeclaredMethod("resume")) { dispatch { onResume() } }
        }
        for (method in animator.declaredMethods) {
            when (method.name) {
                "startWallpaperAnimation\$lambda\$0\$3" -> runCatching {
                    observeAfter(method) { dispatch { onPause() } }
                }
                "startWallpaperAnimation\$lambda\$0\$2" -> runCatching {
                    observeAfter(method) { dispatch { onResume() } }
                }
                "startWallpaperAnimation\$lambda\$0\$0", "startWallpaperAnimation", "closeStart\$lambda\$2" ->
                    runCatching { ModernHook.deoptimize(method) }
            }
        }
        // 破棄処理のインライン展開を解除する。終了通知そのものでは倍率を変えない。
        runCatching {
            val listener = DexSymbols.findClass(
                "$ANIMATOR\$startWallpaperAnimation\$lambda\$0\$\$inlined\$doOnEnd\$1", loader,
            )
            ModernHook.deoptimize(listener.getDeclaredMethod("onAnimationEnd", Animator::class.java))
        }
    }

    private fun observeAfter(method: Method, action: (ModernHook.Param) -> Unit) {
        hooks += ModernHook.hookMethod(method, object : ModernHook.Callback() {
            override fun afterHookedMethod(param: ModernHook.Param) = action(param)
        }, priority = OBSERVER_PRIORITY)
    }

    private inline fun dispatch(crossinline update: GlassDockWallpaperState.() -> Unit) {
        if (Looper.myLooper() === main.looper) publish { update() }
        else main.post { publish { update() } }
    }

    private inline fun publish(update: GlassDockWallpaperState.() -> Unit) {
        if (closed) return
        val previous = state.scale
        val wasAnimating = state.animating
        state.update()
        main.removeCallbacks(reset)
        state.timeoutAtMs?.let { main.postAtTime(reset, it) }
        if (state.scale != previous || state.animating != wasAnimating) {
            runCatching { changed(state.scale, state.animating) }
        }
    }

    fun close() {
        closed = true
        main.removeCallbacks(reset)
        hooks.forEach { runCatching { it.unhook() } }
        hooks.clear()
    }

    private companion object {
        const val ANIMATOR = "com.honeyspace.transition.anim.WallpaperAnimator"
        const val OBSERVER_PRIORITY = XposedInterface.PRIORITY_DEFAULT + 1
    }
}
