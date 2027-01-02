package net.ryuya_dev.galaxyglass

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.os.Trace
import android.view.Choreographer
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.RelativeLayout
import androidx.annotation.RequiresApi
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.roundToInt

/** 親のパディングに重なる分は負の余白にして、右端・下端での縮小を防ぐ。 */
internal fun dockTrailingMargin(hostSize: Int, trailingPadding: Int, outputEnd: Int): Int =
    hostSize - trailingPadding - outputEnd

internal enum class DockFrameAction { PRESENT, DRAIN_ONLY, SKIP }

/** 描画できない間も新着フレームを取り込み、仮想ディスプレイの入力キューを詰まらせない。 */
internal fun dockFrameAction(
    newFrame: Boolean, hasOutput: Boolean, outputToken: Any?, mirrorVisible: Boolean,
): DockFrameAction = when {
    hasOutput && outputToken != null && mirrorVisible -> DockFrameAction.PRESENT
    newFrame -> DockFrameAction.DRAIN_ONLY
    else -> DockFrameAction.SKIP
}

/** ミラーの親には描画用の面が必要なため、旧版のコンテナ面では代用しない。 */
internal fun resolveRenderingSurfaceControl(type: Class<*>): Method? = runCatching {
    type.getMethod("getRenderingSurfaceControl").takeIf {
        it.returnType == SurfaceControl::class.java && !Modifier.isStatic(it.modifiers)
    }
}.getOrNull()

/** 初回描画に成功するまでの連続失敗と、ホーム表示中の再試行を管理する。 */
internal class GlassDockStreamRetryState {
    var failures = 0
        private set
    var failed = false
        private set
    var retryScheduled = false
        private set

    // 再試行を待つ間は壁紙の定期撮影に切り替えない。
    val supported: Boolean get() = !failed || retryScheduled

    fun recordFailure(hostVisible: Boolean): Long? {
        failures++
        failed = true
        retryScheduled = hostVisible && failures < MAX_FAILURES
        return if (retryScheduled) 1_000L shl (failures - 1) else null
    }

    fun onRetryTimer(hostVisible: Boolean): Boolean {
        if (!retryScheduled) return false
        retryScheduled = false
        return retryIfTransientFailure(hostVisible)
    }

    fun retryIfTransientFailure(hostVisible: Boolean): Boolean {
        if (!failed || failures >= MAX_FAILURES || !hostVisible) return false
        retryScheduled = false
        failed = false
        return true
    }

    fun cancelRetry() {
        retryScheduled = false
    }

    fun markReady() {
        failures = 0
        failed = false
        retryScheduled = false
    }

    companion object {
        const val MAX_FAILURES = 5
    }
}

/** ホームの表示中、壁紙のミラーだけをドック用の描画面に合成する。 */
@RequiresApi(33)
internal class GlassDockStream private constructor(
    host: RelativeLayout,
    private val main: Handler,
    private val worker: Executor,
    private val material: GlassMaterial,
    private val changed: () -> Unit,
    private val contentAlpha: () -> Float,
    private val renderingSurface: Method,
) {
    private data class SourceArea(val crop: Rect, val screen: Rect, val refreshRate: Float)
    private data class Update(val bounds: Rect, val radius: Float, val strength: Int, val dark: Boolean)

    private val owner = WeakReference(host)
    private val density = host.resources.displayMetrics.density
    private val margin = ceil(44 * density).toInt()
    private val movementMargin = ceil(20 * density).toInt()
    private val transform = Matrix()
    private val physicalBounds = RectF()
    private val choreographer = Choreographer.getInstance()
    private var wallpaperScale = 1f
    private var wallpaperAnimating = false
    private var trackUntil = 0L
    private var framePosted = false
    private val pendingAlign = Runnable { align() }
    private val frame = Choreographer.FrameCallback {
        framePosted = false
        // 同じアニメーション処理中に倍率が届いた場合は、描画前の位置確定を待つ。
        if (!main.hasCallbacks(pendingAlign)) align()
    }
    private var latest: Update? = null
    private val power = host.context.getSystemService(PowerManager::class.java)
    private val keyguard = host.context.getSystemService(KeyguardManager::class.java)
    // ホットリロードで GlassHost のコールバックが解除された後もリソースを受け取る。
    private val resourceDelivery = Handler(main.looper)
    private var session: Session? = null
    private val retryState = GlassDockStreamRetryState()
    private val retryCallback = Runnable {
        if (retryState.onRetryTimer(visibleHost() != null)) {
            changed()
            requestUpdate()
        } else if (retryState.failed) {
            changed()
        }
    }
    private var pending: Update? = null
    private var checkingKeyguard = false
    private var keyguardGeneration = 0L
    private val windowReleases = mutableListOf<Runnable>()

    val supported: Boolean get() = retryState.supported
    val ownsPlate: Boolean get() = session != null
    val transitionActive: Boolean get() = wallpaperAnimating || (wallpaperScale == 1f && SystemClock.uptimeMillis() < trackUntil)

    fun update(bounds: Rect, radius: Float, strength: Int, dark: Boolean) {
        if (bounds.isEmpty) return
        latest = Update(Rect(bounds), radius, strength, dark)
        requestUpdate()
    }

    private fun requestUpdate() {
        if (retryState.failed || visibleHost() == null) return
        pending = latest
        checkKeyguard()
    }

    fun refreshWallpaper() {
        session?.refreshMirror = true
    }

    fun stopTransition() {
        cancelRetry()
        stopTracking()
        session?.setMirrorVisible(false)
    }

    private fun stopTracking() {
        main.removeCallbacks(pendingAlign)
        if (framePosted) choreographer.removeFrameCallback(frame)
        framePosted = false
        trackUntil = 0L
    }

    private fun cancelRetry() {
        main.removeCallbacks(retryCallback)
        retryState.cancelRetry()
    }

    fun retryIfTransientFailure(): Boolean {
        if (!retryState.retryIfTransientFailure(visibleHost() != null)) return false
        main.removeCallbacks(retryCallback)
        changed()
        requestUpdate()
        return true
    }

    fun followTransition() {
        if (visibleHost() == null) return
        trackUntil = SystemClock.uptimeMillis() + TRANSITION_MS
        if (retryIfTransientFailure()) return
        // 既存の出力はすぐに再開し、新規作成と画面寸法の更新はロック確認後に行う。
        align()
        requestUpdate()
    }

    fun onWallpaperScaleChanged(scale: Float, animating: Boolean) {
        if (wallpaperScale == scale && wallpaperAnimating == animating) return
        wallpaperScale = scale
        wallpaperAnimating = animating
        if (!animating && scale != 1f) stopTracking()
        if (visibleHost() != null) {
            trackMotion()
            // ビューが再描画されない壁紙ズームの終盤だけ、フレーム処理直後に追従する。
            if (!main.hasCallbacks(pendingAlign)) main.post(pendingAlign)
        }
    }

    private fun trackMotion() {
        trackUntil = maxOf(trackUntil, SystemClock.uptimeMillis() + MOTION_MS)
    }

    private fun visibleHost(): RelativeLayout? = owner.get()?.takeIf {
        it.isAttachedToWindow && it.windowVisibility == View.VISIBLE
    }

    private fun checkKeyguard() {
        if (checkingKeyguard || pending == null) return
        checkingKeyguard = true
        val generation = keyguardGeneration
        try {
            worker.execute {
                Trace.beginSection("GlassDockStream.keyguard")
                val unlocked = try {
                    runCatching { power?.isInteractive == true && keyguard?.isKeyguardLocked == false }.getOrDefault(false)
                } finally {
                    Trace.endSection()
                }
                main.post {
                    checkingKeyguard = false
                    if (generation == keyguardGeneration) {
                        val update = pending
                        pending = null
                        if (!unlocked) close()
                        else if (update != null) updateUnlocked(update)
                    }
                    checkKeyguard()
                }
            }
        } catch (_: RejectedExecutionException) {
            checkingKeyguard = false
            close()
        }
    }

    private fun updateUnlocked(update: Update) {
        val host = visibleHost() ?: return
        val (bounds, radius, strength, dark) = update
        val display = host.display ?: return
        val screen = host.context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds ?: return
        if (screen.isEmpty) return
        transform.reset()
        host.transformMatrixToGlobal(transform)
        physicalBounds.set(bounds)
        transform.mapRect(physicalBounds)
        val crop = Rect()
        physicalBounds.roundOut(crop)
        crop.inset(-margin, -margin)
        if (!crop.intersect(0, 0, screen.width(), screen.height())) return
        val rate = display.supportedModes.maxOfOrNull { it.refreshRate }?.coerceAtMost(120f) ?: display.refreshRate
        val current = session
        if (current != null && current.source.screen == screen && current.source.refreshRate == rate &&
            current.source.crop.contains(crop)) {
            current.update(host, bounds, shape(bounds, current.source, radius, strength, dark))
            align()
            return
        }
        // ホーム復帰時の拡大縮小、移動、壁紙ズームを同じ切り出し領域で扱う。
        val bottomBand = Rect(0, screen.height() * 2 / 3, screen.width(), screen.height())
        val sourceCrop = if (bottomBand.contains(crop)) bottomBand else crop.apply {
            inset(-movementMargin, -movementMargin)
            if (!intersect(0, 0, screen.width(), screen.height())) return
        }
        releaseSession(afterTransition = true)
        val source = SourceArea(sourceCrop, screen, rate)
        val next = Session(host, source, bounds, shape(bounds, source, radius, strength, dark))
        session = next
        try {
            next.attach(host)
            align()
            changed()
        } catch (error: Exception) {
            fail(next, error)
        }
    }

    private fun sample(width: Int, height: Int, crop: Rect, wallpaper: BackdropTransform) =
        GlassDockWallpaperTransform.mapDockSample(
            physicalBounds.left, physicalBounds.top, width.toFloat(), height.toFloat(),
            physicalBounds.width(), physicalBounds.height(), crop.left, crop.top, wallpaper,
        )

    private fun wallpaperTransform(source: SourceArea) = GlassDockWallpaperTransform.computeWallpaperTransform(
        wallpaperScale, source.screen.width(), source.screen.height(),
    )

    private fun shape(bounds: Rect, source: SourceArea, radius: Float, strength: Int, dark: Boolean): GlassDockRenderer.Shape {
        val crop = source.crop
        val sample = sample(bounds.width(), bounds.height(), crop, wallpaperTransform(source))
        return GlassDockRenderer.Shape(
            bounds.width(), bounds.height(), sample.leftInSource, sample.topInSource,
            sample.screenScaleX, sample.screenScaleY, crop.width(), crop.height(),
            radius, density, strength / 100f, dark,
        )
    }

    private fun ancestorAlpha(host: View): Float {
        var view: View? = host
        var alpha = 1f
        while (view != null) {
            if (view.visibility != View.VISIBLE) return 0f
            alpha = combineDockAlpha(alpha, view.alpha)
            view = view.parent as? View
        }
        return alpha
    }

    fun align() {
        main.removeCallbacks(pendingAlign)
        val active = session ?: return
        val host = visibleHost() ?: return stopTransition()
        active.alignOutput(host, wallpaperTransform(active.source))
        if (!active.outputConnected) return stopTransition()
        active.setMirrorVisible(true)
        // 静止中は予約しない。描画前の通知と同じフレームに重複して予約しない。
        if (session === active && !framePosted && transitionActive) {
            framePosted = true
            choreographer.postFrameCallback(frame)
        }
    }

    fun close() {
        cancelRetry()
        closeSession()
    }

    private fun closeSession() {
        keyguardGeneration++
        pending = null
        stopTracking()
        releaseSession(afterTransition = false)
        for (release in windowReleases.toList()) {
            main.removeCallbacks(release)
            release.run()
        }
    }

    private fun releaseSession(afterTransition: Boolean) {
        val active = session ?: return
        session = null
        active.close(afterTransition)
        changed()
    }

    private fun releaseWindow(window: Presentation?, display: VirtualDisplay?, afterTransition: Boolean) {
        if (window == null && display == null) return
        val release = object : Runnable {
            override fun run() {
                windowReleases.remove(this)
                Trace.beginSection("GlassDockStream.releaseWindow")
                try {
                    runCatching { window?.dismiss() }
                    runCatching { display?.release() }
                } finally {
                    Trace.endSection()
                }
            }
        }
        if (!afterTransition) {
            release.run()
            return
        }
        windowReleases += release
        if (!main.postDelayed(release, WINDOW_RELEASE_DELAY_MS)) release.run()
    }

    private fun fail(active: Session, error: Exception) {
        if (session !== active) return
        cancelRetry()
        // 解放時の変更通知でも再試行待ちを判別できるよう、先に状態を更新する。
        val delay = retryState.recordFailure(visibleHost() != null)
        HookEntry.log(
            "GLASS_DOCK_STREAM_UNAVAILABLE ${error.javaClass.simpleName} ${error.message} failures=${retryState.failures}"
        )
        closeSession()
        if (delay == null || !retryState.retryScheduled) return
        if (visibleHost() == null || !main.postDelayed(retryCallback, delay)) {
            retryState.cancelRetry()
            changed()
        }
    }

    private inner class Session(
        host: RelativeLayout,
        val source: SourceArea,
        initialBounds: Rect,
        initialShape: GlassDockRenderer.Shape,
    ) : SurfaceHolder.Callback {
        private val outputBounds = Rect(initialBounds)
        private val lastBounds = RectF()
        private var lastWallpaper = GlassDockWallpaperTransform.IDENTITY
        private val output = SurfaceView(host.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // 描画面をホームのウィンドウの背後に配置する。
            // アイコンと縁取りは壁紙の次のフレームを待たずに手前に描画する。
            holder.setFormat(PixelFormat.TRANSLUCENT)
            holder.addCallback(this@Session)
        }
        private val container = FrameLayout(host.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(output, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            foreground = object : Drawable() {
                override fun draw(canvas: Canvas) {
                    val optics = shape
                    material.draw(canvas, 0f, 0f, bounds.width().toFloat(), bounds.height().toFloat(),
                        optics.corner, optics.corner, (optics.strength * 100).roundToInt(), optics.dark)
                }

                override fun setAlpha(alpha: Int) = Unit
                override fun setColorFilter(filter: ColorFilter?) = Unit
                @Deprecated("Required by Drawable")
                override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
            }
        }
        private var thread: HandlerThread? = null
        @Volatile private var graphics: Handler? = null
        // SurfaceHolder は同じ Surface を再利用するため、出力の世代を別に識別する。
        @Volatile private var outputToken: Any? = null
        private var virtualDisplay: VirtualDisplay? = null
        @Volatile private var mirrorVisible = false
        private var presentation: Presentation? = null
        private var mirror: SurfaceControl? = null
        private var mirrorTarget: SurfaceView? = null
        var refreshMirror = false
        @Volatile private var mirrorGeneration = 0L
        private var mirrorPending = false
        @Volatile private var closed = false
        @Volatile private var shape = initialShape
        private val renderer = GlassDockRenderer()
        private var drewFrame = false
        private val applyStyle = Runnable { present(newFrame = false) }
        private var refractionFade: ValueAnimator? = null
        private val startTimeout = Runnable {
            if (!closed && !ready) fail(this, IllegalStateException("Wallpaper stream produced no frames"))
        }
        private var ready = false

        val outputConnected: Boolean get() = outputToken != null

        private fun visibleOutputHost(): RelativeLayout? = if (outputConnected) visibleHost() else null

        private fun syncAlpha(host: View): Float {
            // 縁取りは親の透明度を継承する。独立した描画面だけに祖先の分も掛ける。
            val alpha = contentAlpha()
            if (container.alpha != alpha) container.alpha = alpha
            return combineDockAlpha(ancestorAlpha(host), alpha)
        }

        fun attach(host: RelativeLayout) {
            shape = shape.copy(opacity = syncAlpha(host))
            host.addView(container, 0, layout(host))
        }

        private fun layout(host: RelativeLayout) =
            RelativeLayout.LayoutParams(outputBounds.width(), outputBounds.height()).apply {
                addRule(RelativeLayout.ALIGN_PARENT_LEFT)
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
                leftMargin = outputBounds.left - host.paddingLeft
                topMargin = outputBounds.top - host.paddingTop
                rightMargin = dockTrailingMargin(host.width, host.paddingRight, outputBounds.right)
                bottomMargin = dockTrailingMargin(host.height, host.paddingBottom, outputBounds.bottom)
            }

        fun update(host: RelativeLayout, bounds: Rect, shape: GlassDockRenderer.Shape) {
            if (outputBounds != bounds) {
                outputBounds.set(bounds)
                container.layoutParams = layout(host)
            }
            val next = shape.copy(edgeMix = this.shape.edgeMix, opacity = syncAlpha(host))
            if (this.shape == next) return
            this.shape = next
            lastBounds.setEmpty()
            container.invalidate()
            requestStyle()
        }

        fun alignOutput(host: View, wallpaper: BackdropTransform, requestDraw: Boolean = true) {
            // 合成後の不透明度が同じでも、縁取りの不透明度だけ変わることがある。
            val effectiveAlpha = syncAlpha(host)
            val old = shape
            val outputWidth = output.width
            val outputHeight = output.height
            if (!outputConnected || !output.isAttachedToWindow || outputWidth <= 0 || outputHeight <= 0) {
                if (old.opacity != effectiveAlpha) shape = old.copy(opacity = effectiveAlpha)
                return
            }
            transform.reset()
            output.transformMatrixToGlobal(transform)
            physicalBounds.set(0f, 0f, outputWidth.toFloat(), outputHeight.toFloat())
            transform.mapRect(physicalBounds)
            if (lastBounds == physicalBounds && lastWallpaper == wallpaper && old.opacity == effectiveAlpha &&
                old.width == outputWidth && old.height == outputHeight) return
            lastBounds.set(physicalBounds)
            lastWallpaper = wallpaper
            trackMotion()
            val sample = sample(outputWidth, outputHeight, source.crop, wallpaper)
            val next = old.copy(
                width = outputWidth, height = outputHeight,
                leftInSource = sample.leftInSource, topInSource = sample.topInSource,
                screenScaleX = sample.screenScaleX, screenScaleY = sample.screenScaleY, opacity = effectiveAlpha,
            )
            if (old == next) return
            shape = next
            if (requestDraw) requestStyle()
        }

        private fun updateStartTimeout(visible: Boolean, restart: Boolean = false) {
            // 描画面の生成待ちには期限を設けるが、共有スレッドでのミラー取得待ちは除外する。
            if (!visible || (mirror == null && mirrorPending)) {
                main.removeCallbacks(startTimeout)
                return
            }
            if (ready || virtualDisplay == null) return
            if (restart) main.removeCallbacks(startTimeout)
            if (!main.hasCallbacks(startTimeout)) main.postDelayed(startTimeout, SOURCE_TIMEOUT_MS)
        }

        fun setMirrorVisible(visible: Boolean) {
            try {
                if (mirror?.isValid == false) detachMirror()
                if (visible && (refreshMirror || (mirror == null && !mirrorPending))) {
                    val target = mirrorTarget
                    if (target != null && target.holder.surface.isValid && target.width > 0 && target.height > 0) {
                        requestMirror(target, target.width, target.height)
                    }
                }
                updateStartTimeout(visible)
                val layer = mirror ?: return
                if (mirrorVisible == visible) return
                // 仮想ディスプレイの出力を切り離すと、復帰しても壁紙の供給が止まる端末がある。
                mirrorVisible = visible
                SurfaceControl.Transaction().use { it.setVisibility(layer, visible).apply() }
                if (visible) {
                    refractionFade?.resume()
                    requestStyle()
                } else pauseMirror()
            } catch (error: RuntimeException) {
                fail(this, error)
            }
        }

        private fun pauseMirror() {
            // 非表示やミラーの切断後は、復帰時のスタイル再描画より先に古い壁紙を破棄する。
            if (!closed) graphics?.postAtFrontOfQueue { renderer.invalidateFrame() }
            refractionFade?.pause()
        }

        private fun requestStyle() {
            graphics?.let { if (!it.hasCallbacks(applyStyle)) it.post(applyStyle) }
        }

        override fun surfaceCreated(holder: SurfaceHolder) = Unit

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            val target = holder.surface
            if (closed || !target.isValid) return
            val token = Any()
            outputToken = token
            val handler = graphics ?: run {
                val renderThread = HandlerThread("OneUiDockGlass").apply { start() }
                thread = renderThread
                Handler(renderThread.looper).also { graphics = it }
            }
            // 接続直後の描画に最新の位置と倍率を渡し、接続前の出力には描画を予約しない。
            owner.get()?.let { host ->
                alignOutput(host, wallpaperTransform(source), requestDraw = false)
            }
            handler.post {
                if (closed || outputToken !== token || !target.isValid) return@post
                try {
                    // 初回の処理が実行前に取り消されることもあるため、開始済みかは描画側で判定する。
                    if (renderer.started) {
                        renderer.attachOutput(target)
                        present(newFrame = false)
                        return@post
                    }
                    val sampleWidth = (source.crop.width() + 1) / 2
                    val sampleHeight = (source.crop.height() + 1) / 2
                    val surface = renderer.start(target, sampleWidth, sampleHeight)
                    renderer.observe(handler) { present(newFrame = true) }
                    main.post {
                        if (!closed) try {
                            showSource(surface, sampleWidth, sampleHeight)
                        } catch (error: Exception) {
                            fail(this, error)
                        }
                    }
                } catch (error: Exception) {
                    main.post { fail(this, error) }
                }
            }
            // 出力の接続を先にキューへ入れ、ミラー再表示後の最初のフレームを新しい出力で受ける。
            followTransition()
        }

        private fun showSource(sourceSurface: Surface, width: Int, height: Int) {
            val context = container.context
            val displays = checkNotNull(context.getSystemService(DisplayManager::class.java))
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            val dpi = context.resources.displayMetrics.densityDpi
            val display = if (Build.VERSION.SDK_INT >= 34) {
                val config = VirtualDisplayConfig.Builder("One UI dock wallpaper", width, height, dpi)
                    .setFlags(flags)
                    .setSurface(sourceSurface)
                    .setRequestedRefreshRate(source.refreshRate)
                    .build()
                displays.createVirtualDisplay(config)
            } else {
                displays.createVirtualDisplay("One UI dock wallpaper", width, height, dpi, sourceSurface, flags)
            }
            virtualDisplay = checkNotNull(display) { "Wallpaper display not available" }
            val window = Presentation(context, display.display)
            presentation = window
            val target = SurfaceView(window.context).apply {
                setZOrderOnTop(true)
                holder.setFormat(PixelFormat.TRANSLUCENT)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = Unit

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        if (closed) return
                        refreshMirror = true
                        setMirrorVisible(visibleOutputHost() != null)
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        mirrorGeneration++
                        mirrorPending = false
                        runCatching { detachMirror() }
                        if (!closed) updateStartTimeout(visibleOutputHost() != null)
                    }
                })
            }
            mirrorTarget = target
            window.setContentView(target, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            window.window?.apply {
                setBackgroundDrawableResource(android.R.color.transparent)
                addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
                attributes = attributes.apply {
                    this.width = MATCH_PARENT
                    this.height = MATCH_PARENT
                    fitInsetsTypes = 0
                    dimAmount = 0f
                    windowAnimations = 0
                }
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            window.show()
            window.window?.insetsController?.hide(WindowInsets.Type.systemBars())
            setMirrorVisible(visibleOutputHost() != null)
        }

        private fun requestMirror(target: SurfaceView, width: Int, height: Int) {
            refreshMirror = false
            mirrorPending = true
            val generation = ++mirrorGeneration
            worker.execute {
                if (closed || generation != mirrorGeneration) return@execute
                Trace.beginSection("GlassDockStream.requestMirror")
                val result = try {
                    runCatching {
                        if (keyguard?.isKeyguardLocked != false) return@runCatching null
                        val manager = DexSymbols.findClass("android.view.WindowManagerGlobal")
                            .getMethod("getWindowManagerService").invoke(null)
                        val method = DexSymbols.findClass("android.view.IWindowManager")
                            .getMethod("mirrorWallpaperSurface", Int::class.javaPrimitiveType)
                        checkNotNull(method.invoke(manager, Display.DEFAULT_DISPLAY) as? SurfaceControl) {
                            "Visible wallpaper not available"
                        }
                    }
                } finally {
                    Trace.endSection()
                }
                val layer = result.getOrNull()
                if (!resourceDelivery.post {
                        if (closed || generation != mirrorGeneration) {
                            layer?.release()
                            return@post
                        }
                        mirrorPending = false
                        if (!target.holder.surface.isValid) {
                            layer?.release()
                            updateStartTimeout(visibleOutputHost() != null)
                            return@post
                        }
                        try {
                            val available = result.getOrThrow()
                            if (available == null) this@GlassDockStream.close()
                            else attachMirror(available, target, width, height)
                        } catch (error: Exception) {
                            if (layer != null && mirror !== layer) layer.release()
                            fail(this@Session, error)
                        }
                    }) {
                    layer?.release()
                }
            }
        }

        private fun attachMirror(layer: SurfaceControl, target: SurfaceView, width: Int, height: Int) {
            detachMirror()
            check(layer.isValid) { "Visible wallpaper not available" }
            mirror = layer
            val parent = renderingSurface.invoke(target) as? SurfaceControl
            check(parent != null && parent.isValid) { "Wallpaper target not available" }
            val crop = source.crop
            val scaleX = width.toFloat() / crop.width()
            val scaleY = height.toFloat() / crop.height()
            mirrorVisible = visibleOutputHost() != null
            SurfaceControl.Transaction().use {
                it.reparent(layer, parent)
                    .setCrop(layer, Rect(0, 0, source.screen.width(), source.screen.height()))
                    .setScale(layer, scaleX, scaleY)
                    .setPosition(layer, -crop.left * scaleX, -crop.top * scaleY)
                    .setVisibility(layer, mirrorVisible)
                // 仮想ディスプレイでは壁紙アプリが低い更新頻度を要求するため、
                // ホームの最大 120 Hz の描画に合わせてミラーの更新頻度を指定する。
                it.setFrameRate(layer, source.refreshRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ALWAYS)
                it.setFrameRate(parent, source.refreshRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ALWAYS)
                it.apply()
            }
            // 接続前の経過時間にかかわらず、最初のフレームを待つ時間を確保する。
            updateStartTimeout(mirrorVisible, restart = true)
            if (mirrorVisible) refractionFade?.resume()
            HookEntry.log("GLASS_DOCK_STREAM_MIRRORED ${width}x$height at ${virtualDisplay?.display?.refreshRate} Hz")
        }

        private fun detachMirror() {
            val surface = mirror ?: return
            mirror = null
            mirrorVisible = false
            pauseMirror()
            try {
                if (!surface.isValid) return
                SurfaceControl.Transaction().use { it.reparent(surface, null).apply() }
            } finally {
                surface.release()
            }
        }

        private fun present(newFrame: Boolean) {
            // 終了済みのセッションでも、待ち行列の処理が残っている場合がある。
            if (closed || graphics?.looper !== android.os.Looper.myLooper()) return
            try {
                val drawn = when (dockFrameAction(newFrame, renderer.hasOutput, outputToken, mirrorVisible)) {
                    DockFrameAction.PRESENT -> renderer.draw(shape, newFrame)
                    DockFrameAction.DRAIN_ONLY -> {
                        renderer.drainFrame()
                        return
                    }
                    DockFrameAction.SKIP -> return
                }
                if (drawn && !drewFrame) {
                    drewFrame = true
                    main.post {
                        if (!closed) {
                            ready = true
                            main.removeCallbacks(retryCallback)
                            retryState.markReady()
                            main.removeCallbacks(startTimeout)
                            refractionFade = ValueAnimator.ofFloat(0f, 1f).apply {
                                duration = 100L
                                interpolator = TRANSITION_INTERPOLATOR
                                addUpdateListener {
                                    shape = shape.copy(edgeMix = it.animatedValue as Float)
                                    requestStyle()
                                }
                                start()
                                if (!mirrorVisible) pause()
                            }
                            HookEntry.log("GLASS_DOCK_STREAM_DRAWN")
                        }
                    }
                }
            } catch (error: Exception) {
                // 描画の待機中に出力先が解放される場合がある。
                if (closed || graphics?.looper !== android.os.Looper.myLooper()) return
                main.post { fail(this, error) }
            }
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            outputToken = null
            if (!closed) stopTracking()
            setMirrorVisible(false)
            val handler = graphics ?: return
            val detached = CountDownLatch(1)
            // 待機中のフレームよりも出力の切断を優先する。
            val posted = handler.postAtFrontOfQueue {
                try {
                    renderer.detachOutput()
                } catch (error: Exception) {
                    main.post { fail(this, error) }
                } finally {
                    detached.countDown()
                }
            }
            if (!posted) return
            try {
                if (!detached.await(OUTPUT_DETACH_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    HookEntry.log("GLASS_DOCK_OUTPUT_DETACH_TIMEOUT")
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        fun close(afterTransition: Boolean) {
            closed = true
            ready = false
            main.removeCallbacks(startTimeout)
            refractionFade?.cancel()
            refractionFade = null
            runCatching { detachMirror() }
            val oldWindow = presentation
            val oldDisplay = virtualDisplay
            presentation = null
            mirrorTarget = null
            virtualDisplay = null
            graphics?.post { renderer.close() }
            (container.parent as? RelativeLayout)?.removeView(container)
            thread?.quitSafely()
            graphics = null
            thread = null
            // ミラーとドックの出力は切り離し済み。HWUI の待機が発生しうるため、
            // 仮想ディスプレイのウィンドウ解放はホームの遷移後まで遅らせる。
            releaseWindow(oldWindow, oldDisplay, afterTransition)
        }
    }

    companion object {
        private val TRANSITION_INTERPOLATOR by lazy { DecelerateInterpolator() }
        private const val MOTION_MS = 160L
        private const val TRANSITION_MS = 400L
        private const val WINDOW_RELEASE_DELAY_MS = 350L
        private const val OUTPUT_DETACH_TIMEOUT_MS = 250L
        private const val SOURCE_TIMEOUT_MS = 4_000L
        private val renderingControl = resolveRenderingSurfaceControl(SurfaceView::class.java)

        fun create(host: RelativeLayout, main: Handler, worker: Executor, material: GlassMaterial,
            changed: () -> Unit, contentAlpha: () -> Float): GlassDockStream? =
            renderingControl?.let { GlassDockStream(host, main, worker, material, changed, contentAlpha, it) }
    }
}
