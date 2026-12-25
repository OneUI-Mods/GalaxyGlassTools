package net.ryuya_dev.galaxyglass

import android.app.Application
import android.app.Dialog
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import net.ryuya_dev.galaxyglass.compat.DexSymbols

internal class GlassCaptureHost(
    private val app: Application,
    private val loader: ClassLoader,
    private val process: String,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = BackgroundExecutors.serial("GlassCaptureConfig")
    private val runtime = GlassCaptureRuntime(app, worker)
    private val toolbar = CaptureToolbarGlass(runtime)
    private val dialogs = RecordingStartGlass(runtime)
    private var observer: ContentObserver? = null
    @Volatile private var retired = false

    fun readyForHotReload() =
        dialogs.readyForHotReload() && worker.activeCount == 0 && worker.queue.isEmpty()

    fun exportState() = toolbar.exportState()

    fun close() {
        retired = true
        main.removeCallbacksAndMessages(null)
        observer?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
        observer = null
        dialogs.close()
        toolbar.close()
        worker.shutdownNow()
    }

    fun start(state: Any? = null) {
        toolbar.install(loader)
        toolbar.importState(state)
        if (process == "${GlassTargets.CAPTURE}:screenrecorder" || process == GlassTargets.CAPTURE) {
            installDialogs(dialogs)
        }
        val config = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = read()
        }
        app.contentResolver.registerContentObserver(ConfigProvider.URI, false, config)
        observer = config
        read()
    }

    private fun read() {
        if (retired) return
        worker.execute {
            val config = runCatching {
                app.contentResolver.call(ConfigProvider.URI, "config", null, null)
            }.getOrNull()
            main.post {
                if (retired) return@post
                runtime.update(config?.getBoolean(GlassTargets.CAPTURE_SETTING) == true,
                    config?.getInt(GlassAppearance.STRENGTH, GlassAppearance.DEFAULT_STRENGTH) ?: 0,
                    config?.getInt(GlassAppearance.TINT, GlassAppearance.DEFAULT_TINT) ?: GlassAppearance.DEFAULT_TINT)
            }
        }
    }

    private fun installDialogs(glass: RecordingStartGlass) {
        runCatching {
            ModernHook.aroundMethod(Dialog::class.java.getMethod("show")) { chain ->
                val result = chain.proceed()
                val dialog = chain.thisObject as Dialog
                runCatching {
                    when (dialog.window?.peekDecorView()?.tag) {
                        START_DIALOG -> glass.attach(dialog)
                        TARGET_PICKER -> glass.attach(dialog, captureBackdrop = false)
                    }
                }.onFailure { HookEntry.log("Capture dialog glass unavailable: ${it.javaClass.simpleName}") }
                result
            }
        }.onFailure { HookEntry.log("Capture tagged dialog hook unavailable: ${it.javaClass.simpleName}") }
        runCatching { installRecordingStartHook(glass) }
            .onFailure { HookEntry.log("Recording start hook unavailable: ${it.javaClass.simpleName}") }
    }

    private fun installRecordingStartHook(glass: RecordingStartGlass) {
        val controller = DexSymbols.findClass(
            "com.samsung.android.app.smartcapture.screenrecorder.ScreenRecorderController", false, loader)
        val popup = controller.getDeclaredField("mSoundSettingSuggestionPopup").apply { isAccessible = true }
        val record = controller.getDeclaredMethod("showSoundSettingSuggestionPopup")
        check(record.returnType == Void.TYPE && Dialog::class.java.isAssignableFrom(popup.type))
        check(!java.lang.reflect.Modifier.isStatic(record.modifiers) &&
            !java.lang.reflect.Modifier.isStatic(popup.modifiers))
        ModernHook.aroundMethod(record) { chain ->
            val result = chain.proceed()
            runCatching {
                val dialog = popup.get(chain.thisObject) as? Dialog ?: return@runCatching
                dialog.window?.decorView?.setTag(START_DIALOG)
                glass.attach(dialog)
            }.onFailure { HookEntry.log("Recording start glass unavailable: ${it.javaClass.simpleName}") }
            result
        }
    }

    private companion object {
        const val TARGET_PICKER = "net.ryuya_dev.galaxyglass.capture_target"
        const val START_DIALOG = "net.ryuya_dev.galaxyglass.capture_start"
    }
}

internal class GlassCaptureRuntime(val context: Context, private val worker: java.util.concurrent.Executor) {
    private val listeners = mutableListOf<() -> Unit>()
    private val drawing = DrawState(::report)
    val enabled get() = drawing.enabled
    var strength = 0
        private set
    var tint = GlassAppearance.DEFAULT_TINT
        private set
    val stockTransparency: Float get() = 1.5f - tint / 100f
    val faceTint: Float get() = .35f + 1.3f * tint / 100f

    internal class DrawState(private val report: (String) -> Unit) {
        var enabled = false
            private set
        private var reported = false

        fun update(active: Boolean) {
            if (enabled == active) return
            enabled = active
            reported = false
            report(if (active) "READY" else "OFF")
        }

        fun didDraw(): Boolean {
            if (!enabled || reported) return false
            reported = true
            report("DRAWN")
            return true
        }
    }

    fun onOptionsChanged(listener: () -> Unit) {
        listeners += listener
    }

    fun update(enabled: Boolean, strength: Int, tint: Int) {
        val active = enabled && strength > 0
        val nextTint = GlassAppearance.tintPercent(tint)
        if (this.enabled == active && this.strength == strength && this.tint == nextTint) return
        this.strength = strength
        this.tint = nextTint
        drawing.update(active)
        listeners.forEach { it() }
    }

    fun didDraw(): Boolean = drawing.didDraw()

    private fun report(state: String) {
        worker.execute { HostStatus.reportFeature(context, GlassTargets.CAPTURE_SETTING, state, "", BuildConfig.VERSION_CODE) }
    }
}
