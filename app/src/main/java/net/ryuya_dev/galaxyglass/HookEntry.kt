package net.ryuya_dev.galaxyglass

import android.app.Activity
import android.app.Application
import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import android.os.UserManager
import android.util.Log
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.PendingOldHooks
import dev.ryuya.xposedkit.ProcessGuards
import net.ryuya_dev.galaxyglass.GlassTargets.CAPTURE
import net.ryuya_dev.galaxyglass.GlassTargets.CAPTURE_SETTING
import net.ryuya_dev.galaxyglass.GlassTargets.HOSTS
import net.ryuya_dev.galaxyglass.GlassTargets.HostStartMode
import net.ryuya_dev.galaxyglass.GlassTargets.LAUNCHER
import net.ryuya_dev.galaxyglass.GlassTargets.SYSTEM_UI
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import net.ryuya_dev.galaxyglass.hook.Hooks
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.ref.WeakReference

internal enum class HostWait { IMMEDIATE, PREPARED, DISCOVERED }

internal fun hostWait(mode: HostStartMode, capture: Boolean, homeEdge: Boolean): HostWait = when {
    capture || homeEdge || mode == HostStartMode.DOCK_ONLY -> HostWait.IMMEDIATE
    mode == HostStartMode.REVIEWED_PREPARED -> HostWait.PREPARED
    else -> HostWait.DISCOVERED
}

class HookEntry : XposedModule() {
    private lateinit var process: String
    private val main = Handler(Looper.getMainLooper())
    private var capture: GlassCaptureHost? = null
    private var appearanceHost: GlassHost? = null
    private var applicationGlass: ApplicationGlassHost? = null
    private var applicationGlassApp: Application? = null
    // 初回Activity/IME起動待ちのシステムアプリもホットリロード引き継ぎ対象にし、拒否連発によるDEXリークを防ぐ。
    private var pendingApplicationGlassApp: Application? = null
    private var pendingApplicationActivity = WeakReference<Activity>(null)
    private var waitingForUnlock = false
    private var pendingApplicationUnlockCancel: CancelHandle? = null
    private var pendingApplicationLifecycle: Application.ActivityLifecycleCallbacks? = null
    private var pendingApplicationIme: WeakReference<InputMethodService> = WeakReference(null)
    private var hostApp: Application? = null
    private var pendingHostUnlockCancel: CancelHandle? = null
    private var hostLoader: ClassLoader? = null
    private var guardMark: Runnable? = null
    private var guardDeadline = 0L
    @Volatile private var reconnectState: Array<*>? = null
    private val pendingOldHooks = PendingOldHooks { error ->
        log("GLASS_OLD_HOOK_UNHOOK_ERROR ${error.javaClass.simpleName}: ${error.message}")
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        process = param.processName
        ModernHook.attach(this)
        Hooks.attach(this)
        GlassComposeCallbacks.configure(moduleApplicationInfo.sourceDir)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        val target = param.packageName
        if (!param.isFirstPackage) return
        if (target !in HOSTS) {
            if (!attachApplicationGlass(param)) detachUnused()
            return
        }
        if (ProcessGuards.isIsolatedProcess() || Process.myUid() / 100000 != 0) return detachUnused()
        val supported = when (target) {
            CAPTURE -> GlassTargets.supportsCaptureGlass()
            LAUNCHER -> GlassTargets.canCheckHomeGlass()
            else -> GlassTargets.canCheckSystemGlass()
        }
        if (!supported) return detachUnused()
        val helper = target == SYSTEM_UI && CrashGuard.isSystemUiAppearanceHelper(process)
        val capture = target == CAPTURE && (process == CAPTURE || process.startsWith("$CAPTURE:"))
        val homeEdge = target == LAUNCHER && process == "$LAUNCHER:cocktailsettings"
        if (!helper && !capture && !homeEdge && process != target) return detachUnused()
        if (homeEdge && !GlassTargets.supportsFullHomeGlass()) return detachUnused()
        val startMode = GlassTargets.resolveHostStartMode(target)
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
        ModernHook.aroundMethod(attach) { chain ->
            val result = chain.proceed()
            val app = chain.thisObject as Application
            if (app.packageName == target) whenHostUnlocked(app) { activity ->
                val initial = WeakReference(activity)
                protectedStartup(app) {
                    val guard = when {
                        capture -> CrashGuard.enterCapture(app, process)
                        helper -> CrashGuard.enterSystemUiAppearanceHelper(app, process)
                        homeEdge -> CrashGuard.enterApplicationGlass(app, process)
                        else -> CrashGuard.enter(app)
                    }
                    if (guard.blocked()) {
                        HostStatus.reportFeature(app, startupFeature(app), "CRASH_GUARD", "", BuildConfig.VERSION_CODE)
                        return@protectedStartup
                    }
                    val loader = param.classLoader
                    fun install() = protectedStartup(app) installHost@{
                        val dockOnly = requiresDockContract(startMode, loader)
                        if (capture) {
                            installCapture(app, loader, null)
                        } else {
                            val dock = if (dockOnly && target == LAUNCHER) {
                                runCatching { GlassDockContract.bind(loader) }.getOrNull()
                            } else null
                            if (dockOnly && dock == null) {
                                // 未対応の契約では試行を取り消し、連続失敗に含めない。
                                guard.healthy()
                                HostStatus.reportFeature(app, startupFeature(app), "UNSUPPORTED",
                                    "Host contract", BuildConfig.VERSION_CODE)
                                return@installHost
                            }
                            installAppearanceHost(app, loader, null,
                                initialActivity = initial.get()?.takeUnless(Activity::isDestroyed), dockContract = dock)
                        }
                        scheduleCaptureHealth(guard, SystemClock.uptimeMillis() + HEALTH_DELAY_MS)
                    }
                    whenHostReady(app, startMode, capture, homeEdge, ::install)
                }
            }
            result
        }
    }

    private fun requiresDockContract(mode: HostStartMode, loader: ClassLoader) =
        mode == HostStartMode.DOCK_ONLY ||
            (mode == HostStartMode.DISCOVERED_OR_DOCK && !DexSymbols.provenTarget(loader))

    private fun whenHostReady(
        app: Application,
        mode: HostStartMode,
        capture: Boolean,
        homeEdge: Boolean,
        install: () -> Unit,
    ) {
        when (hostWait(mode, capture, homeEdge)) {
            HostWait.IMMEDIATE -> install()
            HostWait.PREPARED -> DexSymbols.whenPrepared(app, install)
            HostWait.DISCOVERED -> DexSymbols.whenDiscovered(app, install)
        }
    }

    private fun startupFeature(app: Application) = when {
        app.packageName == CAPTURE -> CAPTURE_SETTING
        process == "$LAUNCHER:cocktailsettings" -> "glass_home_edge_settings"
        app.packageName == LAUNCHER -> GlassAppearance.HOME
        else -> GlassAppearance.SYSTEM_SURFACES
    }

    private fun protectedStartup(app: Application, action: () -> Unit) {
        ModernHook.protectStartup({ startupFailed(app, it) }, action)
    }

    private fun startupFailed(app: Application, error: Throwable) {
        guardMark?.let(main::removeCallbacks)
        guardMark = null
        guardDeadline = 0L
        ModernHook.finishStartup(success = false)
        runCatching { ModernHook.retireDeoptSession() }.onFailure(error::addSuppressed)
        runCatching { appearanceHost?.close() }.onFailure(error::addSuppressed)
        runCatching { capture?.close() }.onFailure(error::addSuppressed)
        DexSymbols.cancelPendingPreparation()
        appearanceHost = null
        capture = null
        hostApp = null
        hostLoader = null
        pendingOldHooks.unhookAll()
        log("GLASS_STARTUP_UNAVAILABLE process=$process ${error.javaClass.simpleName}: ${error.message}")
        HostStatus.reportFeature(app, startupFeature(app), "UNSUPPORTED", error.javaClass.simpleName, BuildConfig.VERSION_CODE)
    }

    private fun whenHostUnlocked(app: Application, ready: (Activity?) -> Unit) {
        var waiting = true
        val cancel = HostStartupGate.whenUnlocked(app) { activity ->
            waiting = false
            pendingHostUnlockCancel = null
            ready(activity)
        }
        // 解除済みの場合は登録中にコールバックが完了するため、取り消し処理を残さない。
        if (waiting) pendingHostUnlockCancel = cancel
    }

    /** 保存に成功した世代だけ、書き込みロックの解放後に待機と解析を止めて旧フックを解除する。 */
    private fun stopForHotReload(save: () -> Unit): Boolean {
        if (!GlassHookDispatch.stop(save)) return false
        try {
            pendingApplicationUnlockCancel?.cancel()
            pendingApplicationUnlockCancel = null
            pendingHostUnlockCancel?.cancel()
            pendingHostUnlockCancel = null
            ModernHook.retireDeoptSession()
        } finally {
            pendingOldHooks.unhookAll()
        }
        return true
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean =
        MainThreadReload.run(main) handOff@{
            val applicationHost = applicationGlass
            val application = applicationGlassApp
            if (applicationHost != null && application != null) {
                if (!applicationHost.canRetire()) return@handOff false
                if (!stopForHotReload {
                        param.setSavedInstanceState(arrayOf(application, application.classLoader,
                            applicationHost.stateForReload(), 0L, true))
                    }) return@handOff false
                applicationHost.close()
                applicationGlass = null
                applicationGlassApp = null
                return@handOff true
            }
            val pendingApp = pendingApplicationGlassApp
            if (pendingApp != null) {
                val savedIme = pendingApplicationIme.get()
                if (!stopForHotReload {
                        param.setSavedInstanceState(
                            arrayOf(pendingApp, pendingApp.classLoader, null, 0L, true, savedIme,
                                waitingForUnlock, WeakReference(pendingApplicationActivity.get())),
                        )
                    }) return@handOff false
                pendingApplicationLifecycle?.let {
                    runCatching { pendingApp.unregisterActivityLifecycleCallbacks(it) }
                }
                pendingApplicationLifecycle = null
                pendingApplicationGlassApp = null
                pendingApplicationIme.clear()
                pendingApplicationActivity.clear()
                waitingForUnlock = false
                return@handOff true
            }
            val app = hostApp
            val loader = hostLoader
            val host = capture
            val helper = appearanceHost
            if (app == null || loader == null || (host == null && helper == null)) {
                val state = reconnectState ?: return@handOff false
                if (!stopForHotReload { param.setSavedInstanceState(state) })
                    return@handOff false
                reconnectState = null
                DexSymbols.cancelPendingPreparation()
                return@handOff true
            }
            if (host?.readyForHotReload() == false || helper?.idleForHotReload() == false)
                return@handOff false
            if (helper != null && Build.VERSION.SDK_INT < 33) return@handOff false
            if (!stopForHotReload {
                    val state = if (Build.VERSION.SDK_INT >= 33 && helper != null) helper.stateForReload()
                        else host?.exportState()
                    param.setSavedInstanceState(arrayOf(app, loader, state, guardDeadline))
                }) return@handOff false
            host?.close()
            if (Build.VERSION.SDK_INT >= 33) helper?.close()
            if (helper != null) DexSymbols.cancelPendingPreparation()
            appearanceHost = null
            guardMark?.let(main::removeCallbacks)
            guardMark = null
            guardDeadline = 0L
            capture = null
            hostApp = null
            hostLoader = null
            true
        }

    override fun onHotReloaded(param: HotReloadedParam) {
        pendingOldHooks.track(param.oldHookHandles)
        var deferredOldHooks = false
        try {
            val state = requireNotNull(param.savedInstanceState as? Array<*>)
            val app = requireNotNull(state.getOrNull(0) as? Application)
            val loader = requireNotNull(state.getOrNull(1) as? ClassLoader)
            if (state.getOrNull(4) == true) {
                check(GlassTargets.canCheckApplicationGlass() && ApplicationGlassTargets.includes(app.applicationInfo))
                check(Process.myUid() / 100000 == 0 ||
                    app.getSystemService(UserManager::class.java)?.isManagedProfile == true)
                onModuleLoaded(param)
                check(MainThreadReload.run(main) {
                    reconnectState = state
                    val previous = state.getOrNull(2) as? Array<*>
                    if (previous == null) {
                        val savedIme = state.getOrNull(5) as? InputMethodService
                        val activity = (state.getOrNull(7) as? WeakReference<*>)?.get() as? Activity
                        prepareApplicationGlass(app, savedIme, activity?.takeUnless(Activity::isDestroyed),
                            resumeWaiting = state.getOrNull(6) as? Boolean ?: (savedIme != null))
                    } else {
                        val activity = (previous.firstOrNull() as? WeakReference<*>)?.get() as? Activity
                        installApplicationGlass(app, activity?.takeUnless(Activity::isDestroyed), previous)
                        installInputMethodCreation(app) { applicationGlass?.bindInputMethod(it) }
                    }
                    pendingOldHooks.unhookAll()
                    reconnectState = null
                    reportHotUpdate()
                    true
                }) { "System app main thread was unavailable" }
                return
            }
            val captureTarget = app.packageName == CAPTURE && (param.processName == CAPTURE ||
                param.processName.startsWith("$CAPTURE:"))
            check(captureTarget || isAppearanceHost(param.processName, app.packageName))
            val startMode = GlassTargets.resolveHostStartMode(app.packageName)
            val homeEdge = param.processName == "$LAUNCHER:cocktailsettings"
            onModuleLoaded(param)
            reconnectState = state
            check(MainThreadReload.run(main) {
                val install = {
                    val guard = if (captureTarget) CrashGuard.resumeCapture(app, process)
                        else if (process == LAUNCHER || process == SYSTEM_UI) CrashGuard.resume(app)
                        else CrashGuard.resumeAppearanceHelper(app, process)
                    check(!guard.blocked()) { "Glass startup protection is active" }
                    val deadline = state.getOrNull(3) as? Long ?: 0L
                    if (captureTarget) {
                        installCapture(app, loader, state.getOrNull(2))
                    } else {
                        val appearanceState = state.getOrNull(2) as? Array<*>
                        // 旧版でドックと長押しメニューのみに制限していた端末も、更新後の条件で判定する。
                        val dock = if (requiresDockContract(startMode, loader)) {
                            check(app.packageName == LAUNCHER)
                            GlassDockContract.bind(loader)
                        } else null
                        installAppearanceHost(app, app.classLoader, appearanceState, ready = {
                            reportHotUpdate()
                            reconnectState = null
                        }, dockContract = dock)
                    }
                    if (deadline > 0) scheduleCaptureHealth(guard, deadline)
                    if (captureTarget) {
                        reportHotUpdate()
                        reconnectState = null
                    }
                }
                // 準備済みなら同期的に呼ばれるため、登録前に旧フックの解除をコールバックへ委ねる。
                deferredOldHooks = true
                try {
                    whenHostReady(app, startMode, captureTarget, homeEdge) {
                        // 退避済みの世代から次の世代のフックを解除しない。
                        if (reconnectState !== state) return@whenHostReady
                        pendingOldHooks.unhookAfter { protectedStartup(app, install) }
                    }
                } catch (error: Throwable) {
                    deferredOldHooks = false
                    throw error
                }
                true
            }) { "Glass host main thread was unavailable" }
        } finally {
            if (!deferredOldHooks) pendingOldHooks.unhookAll()
        }
    }

    private fun reportHotUpdate() {
        log("ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} " +
            "version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
    }

    private fun isAppearanceHost(name: String, packageName: String): Boolean =
        (packageName == SYSTEM_UI && (name == SYSTEM_UI || CrashGuard.isSystemUiAppearanceHelper(name))) ||
            (packageName == LAUNCHER && (name == LAUNCHER ||
                (name == "$LAUNCHER:cocktailsettings" && GlassTargets.supportsFullHomeGlass())))

    private fun startHost(
        app: Application,
        loader: ClassLoader,
        feature: String,
        close: () -> Unit,
        start: (AutoDeoptSession) -> Unit,
    ) {
        try {
            val session = ModernHook.beginDeoptSession(loader, feature)
            start(session)
            session.scheduleCallGraph(app)
        } catch (error: Throwable) {
            ModernHook.finishStartup(success = false)
            runCatching { ModernHook.retireDeoptSession() }.onFailure(error::addSuppressed)
            runCatching(close).onFailure(error::addSuppressed)
            throw error
        }
    }

    private fun installAppearanceHost(
        app: Application,
        loader: ClassLoader,
        state: Array<*>?,
        ready: (() -> Unit)? = null,
        initialActivity: Activity? = null,
        dockContract: GlassDockContract? = null,
    ) {
        GlassHookDispatch.track()
        val brief = process == "$SYSTEM_UI:edgelighting"
        val host = GlassHost(app, loader, initialActivity,
            briefOnly = brief,
            systemSurfacesOnly = app.packageName == SYSTEM_UI && process != SYSTEM_UI && !brief,
            homeEdgeOnly = process == "$LAUNCHER:cocktailsettings", dockContract = dockContract)
        startHost(app, loader, feature = "glass_$process", close = {
            if (Build.VERSION.SDK_INT >= 33) host.close()
        }) { session ->
            // ホームなどでは初回設定の反映時にフックを登録する。開始時に対象がなければその時点で解析する。
            var waitingForHooks = false
            host.start(state, failed = { error ->
                if (appearanceHost === host) startupFailed(app, error)
            }) {
                if (waitingForHooks) session.scheduleCallGraph(app)
                ready?.invoke()
                ModernHook.finishStartup(success = true)
            }
            waitingForHooks = session.recordedMethodCount == 0
        }
        appearanceHost = host
        hostApp = app
        hostLoader = loader
    }

    private fun installCapture(app: Application, loader: ClassLoader, state: Any?) {
        GlassHookDispatch.track()
        val host = GlassCaptureHost(app, loader, process)
        startHost(app, loader, feature = "glass_capture_$process", close = host::close) {
            host.start(state)
        }
        ModernHook.finishStartup(success = true)
        capture = host
        hostApp = app
        hostLoader = loader
    }

    private fun scheduleCaptureHealth(guard: CrashGuard, deadline: Long) {
        val mark = Runnable {
            guardMark = null
            guardDeadline = 0L
            guard.healthy()
        }
        guardMark = mark
        guardDeadline = deadline
        main.postAtTime(mark, deadline)
    }

    /** このプロセスにフックを登録しない場合は false を返す。 */
    private fun attachApplicationGlass(param: PackageReadyParam): Boolean {
        if (!GlassTargets.canCheckApplicationGlass() ||
            !ApplicationGlassTargets.allowsProcess(param.packageName, process, ProcessGuards.isIsolatedProcess()) ||
            !ApplicationGlassTargets.includes(param.applicationInfo) || apiVersion < 102 ||
            frameworkProperties and XposedInterface.PROP_CAP_REMOTE == 0L) return false
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
        ModernHook.aroundMethod(attach) { chain ->
            val result = chain.proceed()
            val app = chain.thisObject as Application
            if (app.packageName == param.packageName) {
                if (Process.myUid() / 100000 == 0 ||
                    app.getSystemService(UserManager::class.java)?.isManagedProfile == true
                ) {
                    prepareApplicationGlass(app)
                } else {
                    detachUnused()
                }
            }
            result
        }
        return true
    }

    /** ホット更新の対象がないプロセスでは、次世代の読み込み前に除外できるよう登録を解除する。 */
    private fun detachUnused() {
        log("GLASS_MODULE_DETACHED process=$process")
        detach()
    }

    private fun installApplicationGlass(app: Application, activity: Activity?, previous: Array<*>? = null) {
        GlassHookDispatch.track()
        val preferences = getRemotePreferences(ApplicationGlassConfig.REMOTE)
        val host = ApplicationGlassHost(app, preferences, process)
        startHost(app, app.classLoader, feature = "glass_app_${app.packageName}", close = host::close) {
            host.start(activity, previous)
        }
        ModernHook.finishStartup(success = true)
        applicationGlass = host
        applicationGlassApp = app
    }

    private fun installInputMethodCreation(app: Application, attach: (InputMethodService) -> Unit) {
        if (!ApplicationGlassTargets.hasInputMethodSurfaces(app.packageName)) return
        runCatching {
            val onCreate = InputMethodService::class.java.getMethod("onCreate")
            ModernHook.aroundMethod(onCreate) { chain ->
                val result = chain.proceed()
                val service = chain.thisObject as InputMethodService
                if (service.packageName == app.packageName) attach(service)
                result
            }
        }.onFailure { log("GLASS_APP_INPUT_METHOD_UNAVAILABLE ${app.packageName} ${it.javaClass.simpleName}") }
    }

    private fun prepareApplicationGlass(
        app: Application, initialIme: InputMethodService? = null,
        initialActivity: Activity? = null, resumeWaiting: Boolean = false,
    ) {
        GlassHookDispatch.track()
        waitingForUnlock = false
        var attempts = 0
        var adapterFailed = false
        pendingApplicationActivity = WeakReference(initialActivity)
        var inputMethod = WeakReference<InputMethodService>(initialIme)
        pendingApplicationGlassApp = app
        pendingApplicationIme = WeakReference(initialIme)
        lateinit var lifecycle: Application.ActivityLifecycleCallbacks
        fun clearPending() {
            if (pendingApplicationLifecycle === lifecycle) pendingApplicationLifecycle = null
            if (pendingApplicationGlassApp === app) pendingApplicationGlassApp = null
            pendingApplicationIme.clear()
            pendingApplicationActivity.clear()
        }
        fun start() {
            if (pendingApplicationGlassApp !== app || waitingForUnlock || applicationGlass != null ||
                adapterFailed || attempts >= 3) return
            waitingForUnlock = true
            runCatching {
                val cancel = HostStartupGate.whenUnlocked(app) {
                    if (pendingApplicationGlassApp !== app) return@whenUnlocked
                    pendingApplicationUnlockCancel = null
                    waitingForUnlock = false
                    attempts++
                    runCatching {
                        installApplicationGlass(app, pendingApplicationActivity.get()?.takeUnless(Activity::isDestroyed))
                        app.unregisterActivityLifecycleCallbacks(lifecycle)
                        clearPending()
                        inputMethod.get()?.let { applicationGlass?.bindInputMethod(it) }
                    }.onFailure {
                        adapterFailed = true
                        app.unregisterActivityLifecycleCallbacks(lifecycle)
                        clearPending()
                        log("GLASS_APP_UNAVAILABLE ${app.packageName} ${it.javaClass.simpleName}")
                    }
                }
                if (waitingForUnlock) pendingApplicationUnlockCancel = cancel
            }.onFailure {
                waitingForUnlock = false
                attempts++
                log("GLASS_APP_START_UNAVAILABLE ${app.packageName} ${it.javaClass.simpleName}")
            }
        }
        lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(current: Activity, state: Bundle?) {
                pendingApplicationActivity = WeakReference(current)
                start()
            }

            override fun onActivityPostResumed(current: Activity) {
                if (applicationGlass == null && !waitingForUnlock) {
                    pendingApplicationActivity = WeakReference(current)
                    start()
                }
            }

            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        pendingApplicationLifecycle = lifecycle
        app.registerActivityLifecycleCallbacks(lifecycle)
        installInputMethodCreation(app) { service ->
            inputMethod = WeakReference(service)
            pendingApplicationIme = WeakReference(service)
            val running = applicationGlass
            if (running == null) start() else runCatching { running.bindInputMethod(service) }
                .onFailure { log("GLASS_APP_INPUT_METHOD_UNAVAILABLE ${app.packageName} ${it.javaClass.simpleName}") }
        }
        if (resumeWaiting) start()
        log("GLASS_APP_SCOPE_READY ${app.packageName} process=$process build=${BuildConfig.VERSION_CODE}")
    }

    companion object {
        private const val HEALTH_DELAY_MS = 15_000L

        fun log(message: String) {
            Log.i("GalaxyGlassTools", message)
            ModernHook.log(message)
        }
    }
}
