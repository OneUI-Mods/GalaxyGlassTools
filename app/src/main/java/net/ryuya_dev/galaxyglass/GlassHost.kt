package net.ryuya_dev.galaxyglass

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import androidx.annotation.RequiresApi
import dev.ryuya.xposedkit.HookTransaction
import net.ryuya_dev.galaxyglass.compat.DexRuntimeCache
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ThreadPoolExecutor

/** 割り当てられたホストプロセスの描画処理を開始する。 */
internal class GlassHost(
    private val app: Application,
    private val loader: ClassLoader,
    activity: Activity?,
    private val briefOnly: Boolean = false,
    private val systemSurfacesOnly: Boolean = false,
    private val homeEdgeOnly: Boolean = false,
    private val dockContract: GlassDockContract? = null,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = BackgroundExecutors.serial("OneUiGlassConfig")
    private var captureWorker: ThreadPoolExecutor? = null
    private val systemUi = app.packageName == "com.android.systemui"
    private val material = GlassMaterial(app.resources.displayMetrics.density)
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    @Volatile private var appearance = GlassAppearance()
    private var nightMode = app.resources.configuration.isNightModeActive
    private var homeActivity = WeakReference(activity)
    @Volatile private var unlocked = false
    @Volatile private var screenInteractive = false
    private var screenEventGeneration = 0
    private var quick: GlassQuickTiles? = null
    private val quickRegistration = QuickTileRegistration<GlassQuickTiles>()
    private var quickReady: (() -> Unit)? = null
    private var legacyQuick: GlassLegacyQuickTiles? = null
    private var composePlatesUnavailable = false
    private var cards: GlassNotificationCards? = null
    private var popups: GlassNotificationPopups? = null
    private var notificationShade: GlassNotificationShade? = null
    private var panelBackdrop: GlassPanelBackdrop? = null
    private var volume: GlassVolumePanel? = null
    private var volumePlugin: VolumePluginDiscovery? = null
    private var systemSurfaces: GlassSystemSurfaces? = null
    private var lockScreenState: GlassLockScreenState? = null
    private var dock: GlassHomeSurfaces? = null
    private var edgeSettings: GlassLauncherControls? = null
    private val cleanup = HookTransaction { HookEntry.log("GLASS_HELPER_RETIRE ${it.javaClass.simpleName}") }
    private var configured = false
    private var configurationAttempts = 0
    private var onStartupFailure: ((Throwable) -> Unit)? = null
    private var onReady: (() -> Unit)? = null
    private var reconnectHomeControls: Any? = null
    // 無効化中も標準の修飾子が保持する描画先にだけ再接続できるようにする。
    private var reconnectQuickDraws = emptyList<WeakReference<Any>>()
    private fun savedQuickDraws() = reconnectQuickDraws.mapNotNull { it.get() }.toTypedArray()
    private var retired = false
    private var shadeTouchInstalled = false
    private var drawScheduled = false
    private val shadeFrame = Choreographer.FrameCallback {
        drawScheduled = false
        if (!retired && Build.VERSION.SDK_INT >= 33) refreshPanelSurfaces()
    }
    private val shadeLight = GlassTouchLight {
        if (!drawScheduled && !retired) {
            drawScheduled = true
            Choreographer.getInstance().postFrameCallback(shadeFrame)
        }
    }
    private val unavailable = mutableSetOf<String>()
    private val drawn = mutableSetOf<String>()
    private val reported = mutableMapOf<String, String>()
    private val surfaceStages = mutableMapOf<String, GlassSurfaceStage>()

    fun idleForHotReload(): Boolean = configured && !retired &&
        DexRuntimeCache.isIdle() && isExecutorIdle(worker) && captureWorker?.let(::isExecutorIdle) != false &&
        panelBackdrop?.idleForHotReload() != false && popups?.idleForHotReload() != false &&
        dock?.idleForHotReload() != false && volume?.idleForHotReload() != false && !drawScheduled

    @RequiresApi(33)
    fun stateForReload(): Array<Any?> = arrayOf(systemSurfaces?.stateForReload(),
        edgeSettings?.stateForReload(), homeActivity, dock?.stateForReload(),
        quick?.stateForReload() ?: savedQuickDraws(), volumePlugin?.stateForReload(), appearance.stateForReload(), dockContract != null)

    @RequiresApi(33)
    fun close() {
        if (retired) return
        retired = true
        onStartupFailure = null
        quickRegistration.retire()
        quickReady = null
        onReady = null
        main.removeCallbacksAndMessages(null)
        if (drawScheduled) Choreographer.getInstance().removeFrameCallback(shadeFrame)
        shadeLight.clear()
        val retire = listOf<() -> Unit>(
            { popups?.close() }, { systemSurfaces?.close() }, { edgeSettings?.close() }, { dock?.close() },
            { cards?.close() }, { quick?.close() }, { legacyQuick?.close() },
            { volume?.close() }, { volumePlugin?.close() },
            { lockScreenState?.close() }, { panelBackdrop?.clear() },
        )
        for (action in retire) {
            runCatching(action).onFailure { HookEntry.log("GLASS_HELPER_RETIRE ${it.javaClass.simpleName}") }
        }
        cleanup.releaseAll()
        worker.shutdownNow()
        captureWorker?.shutdownNow()
        captureWorker = null
    }

    fun start(previous: Array<*>? = null, failed: (Throwable) -> Unit, ready: (() -> Unit)? = null) {
        onStartupFailure = failed
        onReady = ready
        if (Build.VERSION.SDK_INT < 33) return
        val supported = when {
            dockContract != null -> GlassTargets.canCheckHomeGlass()
            systemUi -> GlassTargets.canCheckSystemGlass()
            else -> GlassTargets.supportsFullHomeGlass()
        }
        if (!supported) return
        if (homeEdgeOnly) {
            edgeSettings = GlassLauncherControls(app, loader, {
                if (appearance.home && keyguard?.isKeyguardLocked == false) appearance.strength else 0
            }, ::isNight, material, {}, ::reportSurface, edgeSettingsOnly = true)
        }
        if (briefOnly) popups = createPopups()
        edgeSettings?.reconnect(previous?.getOrNull(1))
        val previousHome = (previous?.getOrNull(2) as? WeakReference<*>)?.get() as? Activity
        if (previousHome?.isDestroyed == false) homeActivity = WeakReference(previousHome)
        reconnectHomeControls = previous?.getOrNull(3)
        reconnectQuickDraws = (previous?.getOrNull(4) as? Array<*>).orEmpty()
            .filterNotNull().map { WeakReference(it) }
        if (systemUi && !briefOnly && !systemSurfacesOnly) {
            volumePlugin = runCatching { VolumePluginDiscovery(loader) }
                .onFailure { HookEntry.log("GLASS_VOLUME_PLUGIN_UNAVAILABLE ${it.javaClass.simpleName}") }.getOrNull()
            volumePlugin?.reconnect(previous?.getOrNull(5))
        }
        if (systemUi && !briefOnly && Looper.myLooper() == main.looper) {
            // 外観設定の読み込み中でも初回のレイアウト生成を捕捉する。
            prepareSystemHelper()
        }
        postInitialization {
            if (systemUi && !briefOnly) prepareSystemHelper()
            systemSurfaces?.reconnect(previous?.getOrNull(0))
            nightMode = app.resources.configuration.isNightModeActive
            val component = object : ComponentCallbacks {
                override fun onConfigurationChanged(configuration: Configuration) {
                    val night = configuration.isNightModeActive
                    if (nightMode == night) return
                    nightMode = night
                    if (Build.VERSION.SDK_INT >= 33) refreshSurfaces()
                }

                override fun onLowMemory() = Unit
            }
            app.registerComponentCallbacks(component)
            cleanup.addCleanup { app.unregisterComponentCallbacks(component) }
            unlocked = keyguard?.isKeyguardLocked == false
            if (systemUi) {
                if (!briefOnly && !systemSurfacesOnly) {
                    lockScreenState = runCatching {
                        GlassLockScreenState(app, loader, main, ::refreshLockScreen)
                    }.onFailure {
                        HookEntry.log("GLASS_LOCK_SCREEN_STATE_UNAVAILABLE ${it.javaClass.simpleName}")
                    }.getOrNull()
                }
                trackKeyguard()
            }
            else if (Build.VERSION.SDK_INT >= 33 && !homeEdgeOnly) trackHomeActivity()
            val uri = requireNotNull(ConfigProvider.URI)
            val settings = object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) = read()
            }
            app.contentResolver.registerContentObserver(uri, false, settings)
            cleanup.addCleanup { app.contentResolver.unregisterContentObserver(settings) }
            val previousAppearance = previous?.getOrNull(6) as? Bundle
            if (previousAppearance != null && Build.VERSION.SDK_INT >= 33) {
                refreshPopupUnlock()
                apply(GlassAppearance.read(previousAppearance))
            }
            read()
        }
    }

    private fun postInitialization(action: () -> Unit) {
        main.post {
            if (retired) return@post
            ModernHook.protectStartup({ error ->
                val failed = onStartupFailure
                if (failed == null) {
                    HookEntry.log("GLASS_HOST_UPDATE_FAILED ${error.javaClass.simpleName}")
                } else {
                    runCatching { close() }.onFailure { error.addSuppressed(it) }
                    failed(error)
                }
            }, action)
        }
    }

    @RequiresApi(33)
    internal fun onScreenEvent(action: String?) {
        if (retired) return
        screenEventGeneration++
        setScreenInteractive(action != Intent.ACTION_SCREEN_OFF)
        unlocked = when (action) {
            Intent.ACTION_SCREEN_OFF -> false
            Intent.ACTION_USER_PRESENT -> true
            else -> keyguard?.isKeyguardLocked == false
        }
        if (!unlocked) {
            shadeLight.clear()
            panelBackdrop?.clear()
        }
        refreshQuickSurfaces()
        cards?.refresh()
        popups?.refresh()
        volume?.refresh()
        systemSurfaces?.refresh()
        notificationShade?.refresh()
    }

    private fun trackKeyguard() {
        val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (Build.VERSION.SDK_INT >= 33) onScreenEvent(intent.action)
            }
        }
        app.registerReceiver(screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, Context.RECEIVER_NOT_EXPORTED)
        cleanup.addCleanup { app.unregisterReceiver(screen) }
        val generation = screenEventGeneration
        worker.execute {
            // 画面点灯中に実行中の SystemUI に読み込まれる場合がある。
            val initial = runCatching { power?.isInteractive == true }.getOrDefault(false)
            postInitialization {
                if (generation == screenEventGeneration) {
                    setScreenInteractive(initial)
                    if (Build.VERSION.SDK_INT >= 33) systemSurfaces?.refresh()
                }
            }
        }
    }

    private fun setScreenInteractive(interactive: Boolean) {
        screenInteractive = interactive
        lockScreenState?.setInteractive(interactive)
    }

    private fun refreshLockScreen() {
        if (Build.VERSION.SDK_INT < 33 || !appearance.lockScreen) return
        cards?.refresh()
        systemSurfaces?.refresh()
    }

    private fun lockScreenVisible() = lockScreenState?.visible == true

    private fun safely(stage: String, action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            HookEntry.log("GLASS_HOST $stage ${error.javaClass.simpleName}")
        }
    }

    @RequiresApi(33)
    private fun trackHomeActivity() {
        val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                safely("home_screen") {
                    when (intent.action) {
                        Intent.ACTION_SCREEN_OFF -> dock?.clearDockBackdrops()
                        Intent.ACTION_USER_PRESENT -> dock?.refresh()
                        Intent.ACTION_WALLPAPER_CHANGED -> dock?.wallpaperChanged()
                        else -> Unit
                    }
                }
            }
        }
        app.registerReceiver(screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_WALLPAPER_CHANGED)
        }, Context.RECEIVER_NOT_EXPORTED)
        cleanup.addCleanup { app.unregisterReceiver(screen) }
        // 再生成中に前のホームが破棄されても、新しいホームの描画は維持する。
        val homes = WeakHashMap<Activity, Boolean>()
        homeActivity.get()?.let { homes[it] = true }
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                if (isHomeActivity(activity.javaClass.name)) homes[activity] = false
            }
            override fun onActivityStarted(activity: Activity) {
                if (!isHomeActivity(activity.javaClass.name)) return
                homes[activity] = true
                homeActivity = WeakReference(activity)
                safely("home_started") { dock?.followDockTransition() }
            }
            override fun onActivityResumed(activity: Activity) {
                if (!isHomeActivity(activity.javaClass.name)) return
                homes[activity] = true
                homeActivity = WeakReference(activity)
                safely("home_resumed") {
                    activity.window?.decorView?.let { dock?.find(it) }
                    dock?.refresh()
                }
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                if (activity !in homes) return
                homes[activity] = false
                if (true !in homes.snapshotValues()) safely("home_stopped") { dock?.stopDockTransition() }
            }
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                if (homes.remove(activity) == null) return
                val remaining = homes.snapshotPairs()
                if (homeActivity.get() === activity) {
                    homeActivity = WeakReference(
                        remaining.firstOrNull { it.second }?.first ?: remaining.firstOrNull()?.first,
                    )
                }
                if (remaining.isEmpty()) safely("home_destroyed") { dock?.clearDockBackdrops() }
            }
        }
        app.registerActivityLifecycleCallbacks(lifecycle)
        cleanup.addCleanup { app.unregisterActivityLifecycleCallbacks(lifecycle) }
    }

    private fun read() {
        if (retired) return
        worker.execute {
            val config = runCatching {
                app.contentResolver.call(ConfigProvider.URI, "config", null, null)
            }.getOrNull()
            postInitialization {
                val next = config?.let(GlassAppearance::read)
                if (Build.VERSION.SDK_INT >= 33 && next != null) {
                    configurationAttempts = 0
                    apply(next)
                    if (!configured) {
                        configured = true
                        onReady?.invoke()
                        onReady = null
                        onStartupFailure = null
                    }
                } else if (!configured) {
                    check(configurationAttempts < 5) { "Glass configuration unavailable" }
                    main.postDelayed(::read, 250L shl configurationAttempts++)
                }
            }
        }
    }

    @RequiresApi(33)
    private fun apply(next: GlassAppearance) {
        val changed = appearance != next
        appearance = next
        material.tint = next.tint
        if (systemSurfacesOnly) {
            if (next.systemSurfaces) prepareSystemHelper()
            if (changed) systemSurfaces?.refresh()
            return
        }
        if (systemUi && !briefOnly) {
            val panelsEnabled = next.strength > 0 && (next.quick || next.notifications || next.systemSurfaces)
            if (panelsEnabled) {
                if (!shadeTouchInstalled) installShadeTouch()
                installPanelBackdrop()
            } else {
                shadeLight.clear()
                panelBackdrop?.clear()
            }
            update(GlassAppearance.QUICK, next.quick, quick != null || legacyQuick != null) {
                installQuickSurfaces()
            }
            update(GlassAppearance.NOTIFICATIONS, next.notifications, cards != null) {
                installNotificationCards()
            }
            update(GlassAppearance.LOCK_SCREEN, next.lockScreen,
                lockScreenState != null && systemSurfaces != null && cards != null) {
                checkNotNull(lockScreenState)
                if (systemSurfaces == null) installSystemSurfaces()
                if (cards == null) installNotificationCards()
            }
            update(GlassAppearance.VOLUME, next.volume, volume != null) {
                volume = GlassVolumePanel(app, loader, main, worker, material, volumePlugin,
                    { if (unlocked && appearance.volume) appearance.strength else 0 },
                    { view ->
                        when (appearance.volumeTheme) {
                            1 -> false
                            2 -> true
                            else -> view.resources.configuration.isNightModeActive
                        }
                    }, ::refreshPopupUnlock,
                    { markDrawn(GlassAppearance.VOLUME) })
            }
            update(GlassAppearance.SYSTEM_SURFACES, next.systemSurfaces, systemSurfaces != null) {
                installSystemSurfaces()
            }
            if (QuickTileRegistration.enabled(next)) {
                if (quick == null && legacyQuick == null && GlassAppearance.QUICK !in unavailable && !composePlatesUnavailable) {
                    installQuickSurfaces(allowLegacyFallback = false)
                }
                quick?.let(::resolveQuickTargets)
            } else {
                quick?.let { owner ->
                    quickRegistration.retire()
                    quickReady = null
                    quick = null
                    reconnectQuickDraws = owner.stateForReload().map { WeakReference<Any>(it) }
                    owner.close()
                }
            }
        } else if (!systemUi && !homeEdgeOnly) {
            update(GlassAppearance.HOME, next.home, dock != null) {
                dock = GlassHomeSurfaces(app, loader, main, worker, { if (appearance.home) appearance.strength else 0 },
                    ::isNight, material, { markDrawn(GlassAppearance.HOME) }, ::reportSurface, dockContract)
                homeActivity.get()?.takeUnless(Activity::isDestroyed)?.let { dock?.find(it.window.decorView) }
                dock?.reconnect(reconnectHomeControls)
                reconnectHomeControls = null
            }
        }
        if (changed) refreshSurfaces()
    }

    @RequiresApi(33)
    private fun installNotificationCards() {
        val popupGlass = popups ?: createPopups().also { popups = it }
        cards = GlassNotificationCards(loader, { appearance }, { unlocked }, ::lockScreenVisible,
            ::isNight, { shadeLight.pointer }, material, { panelBackdrop }, popupGlass,
            { markDrawn(GlassAppearance.NOTIFICATIONS) },
            {
                reportSurface(GlassSystemCatalog.LOCK_NOTIFICATIONS, GlassSurfaceStage.DRAWN)
                markDrawn(GlassAppearance.LOCK_SCREEN)
            },
            {
                reportSurface(GlassSystemCatalog.NOTIFICATION_SHELF, GlassSurfaceStage.DRAWN)
                markDrawn(GlassAppearance.NOTIFICATIONS)
            })
    }

    @RequiresApi(33)
    private fun prepareSystemHelper() {
        if (systemSurfaces != null || GlassAppearance.SYSTEM_SURFACES in unavailable) return
        try {
            installSystemSurfaces()
        } catch (error: Exception) {
            unavailable += GlassAppearance.SYSTEM_SURFACES
            HookEntry.log("GLASS_SYSTEM_HELPER_UNAVAILABLE ${error.javaClass.simpleName}")
        } catch (error: LinkageError) {
            unavailable += GlassAppearance.SYSTEM_SURFACES
            HookEntry.log("GLASS_SYSTEM_HELPER_UNAVAILABLE ${error.javaClass.simpleName}")
        }
    }

    @RequiresApi(33)
    private fun installSystemSurfaces() {
        systemSurfaces = GlassSystemSurfaces(
            app, loader, main, { if (appearance.systemSurfaces) appearance.strength else 0 },
            { if (!systemSurfacesOnly && appearance.quick) appearance.strength else 0 },
            { if (appearance.lockScreen) appearance.strength else 0 }, ::lockScreenVisible,
            { unlocked }, ::refreshPopupUnlock, { screenInteractive }, material,
            { panelBackdrop }, !systemSurfacesOnly,
            ::refreshQuickSurfaces,
            { markDrawn(GlassAppearance.SYSTEM_SURFACES) },
            { markDrawn(GlassAppearance.QUICK) },
            { markDrawn(GlassAppearance.LOCK_SCREEN) },
            ::reportSurface,
        )
    }

    @RequiresApi(33)
    private fun installQuickSurfaces(allowLegacyFallback: Boolean = true) {
        val strength = {
            if (appearance.quick && systemSurfaces?.allowsPanelGlass() != false) appearance.strength else 0
        }
        if (!composePlatesUnavailable) {
            try {
                quick = GlassQuickTiles(loader, app.resources, strength,
                    { if (appearance.systemSurfaces && systemSurfaces?.allowsPanelGlass() == true) appearance.strength else 0 },
                    { if (appearance.volume) appearance.strength else 0 },
                    ::isNight, { unlocked }, { shadeLight.pointer }, material, app.resources.displayMetrics.density,
                    { panelBackdrop }, { markDrawn(GlassAppearance.QUICK) },
                    { markDrawn(GlassAppearance.SYSTEM_SURFACES) },
                    { markDrawn(GlassAppearance.VOLUME) }, ::reportSurface, savedQuickDraws())
                quickRegistration.attach(checkNotNull(quick))
                reconnectQuickDraws = emptyList()
                return
            } catch (error: Throwable) {
                if (error !is Exception && error !is LinkageError) throw error
                composePlatesUnavailable = true
                HookEntry.log("GLASS_COMPOSE_PLATES_UNAVAILABLE ${error.javaClass.simpleName}")
            }
        }
        reconnectQuickDraws = emptyList()
        if (!allowLegacyFallback) return
        legacyQuick = GlassLegacyQuickTiles(loader, strength, ::isNight, { unlocked }, { shadeLight.pointer },
            material, { panelBackdrop }, { markDrawn(GlassAppearance.QUICK) })
    }

    @RequiresApi(33)
    private fun resolveQuickTargets(owner: GlassQuickTiles) {
        if (retired || quick !== owner || !QuickTileRegistration.enabled(appearance)) return
        val ready = quickReady ?: {
            postInitialization {
                if (quick === owner) resolveQuickTargets(owner)
            }
        }.also { quickReady = it }
        val dex = GlassQuickTilesDexResolver.resolve(ready) ?: return
        quickRegistration.apply(owner, appearance) { owner.addResolvedTargets(dex, appearance) }
    }

    @RequiresApi(33)
    private fun refreshQuickSurfaces() {
        quick?.refresh()
        legacyQuick?.refresh()
    }

    @RequiresApi(33)
    private fun refreshSurfaces() {
        refreshQuickSurfaces()
        cards?.refresh()
        popups?.refresh()
        notificationShade?.refresh()
        volume?.refresh()
        systemSurfaces?.refresh()
        dock?.refresh()
        edgeSettings?.refresh()
    }

    @RequiresApi(33)
    private fun createPopups() = GlassNotificationPopups(
        loader, main, worker, app.resources.displayMetrics.density,
        { if (unlocked) appearance else GlassAppearance() }, ::refreshPopupUnlock, ::isNight, material,
        briefOnly,
    )

    private fun refreshPopupUnlock() {
        // SystemUI の再読み込み時は、ロック解除通知が届かず解除状態が継続することがある。
        unlocked = power?.isInteractive == true && keyguard?.isKeyguardLocked == false
    }

    @RequiresApi(33)
    private fun installPanelBackdrop() {
        if (retired || panelBackdrop != null) return
        val density = app.resources.displayMetrics.density
        val captureWorker = BackgroundExecutors.serial("OneUiGlassShadeCapture")
        this.captureWorker = captureWorker
        val backdrop = GlassPanelBackdrop(
            main, captureWorker, density, { refreshPanelSurfaces(backdropOnly = true) }, live = true,
        )
        panelBackdrop = backdrop
        var checkedUnlockThisOpening = false
        notificationShade = runCatching {
            GlassNotificationShade(loader, { if (unlocked && appearance.notifications) appearance.strength else 0 },
                { material.tintFactor }, ::isNight, density,
                { view, open ->
                    if (!open) checkedUnlockThisOpening = false
                    else if (!unlocked && !lockScreenVisible() && hasShadeEffects() && !checkedUnlockThisOpening) {
                        checkedUnlockThisOpening = true
                        refreshPopupUnlock()
                    }
                    backdrop.observe(view, open && canCaptureShade())
                },
                { canCaptureShade() && backdrop.needsObservation() },
                { markDrawn(GlassAppearance.NOTIFICATIONS) })
        }.onFailure { HookEntry.log("GLASS_NOTIFICATION_SHADE_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull()
    }

    private fun canCaptureShade() = unlocked && !lockScreenVisible() && hasShadeEffects()

    private fun hasShadeEffects() = appearance.strength > 0 &&
        (appearance.quick || appearance.notifications || appearance.systemSurfaces)

    @RequiresApi(33)
    private fun refreshPanelSurfaces(backdropOnly: Boolean = false) {
        if (appearance.quick || appearance.systemSurfaces) {
            // 指の動きや壁紙の更新ごとに音量アイコンの再レイアウトを発生させない。
            quick?.invalidateDrawNodes()
            legacyQuick?.refresh()
        }
        if (appearance.notifications) {
            if (backdropOnly) cards?.backdropChanged() else cards?.refresh()
        }
        if (appearance.quick || appearance.systemSurfaces) systemSurfaces?.backdropChanged()
    }

    private fun installShadeTouch() {
        shadeTouchInstalled = true
        try {
            val shade = DexSymbols.findClass("com.android.systemui.shade.NotificationShadeWindowView", false, loader)
                .asSubclass(View::class.java)
            val dispatch = shade.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
            ModernHook.aroundMethod(dispatch) { chain ->
                if (appearance.strength > 0 && (appearance.quick || appearance.notifications)) {
                    val event = chain.args[0] as MotionEvent
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        val wasUnlocked = unlocked
                        unlocked = keyguard?.isKeyguardLocked == false
                        if (unlocked != wasUnlocked) notificationShade?.refresh()
                    }
                    if (unlocked) shadeLight.touch(chain.thisObject as View, event)
                }
                chain.proceed()
            }
        } catch (error: Exception) {
            HookEntry.log("GLASS_SHADE_TOUCH_UNAVAILABLE ${error.javaClass.simpleName}")
        }
    }

    private fun update(feature: String, enabled: Boolean, installed: Boolean, install: () -> Unit) {
        var detail = ""
        val state = when {
            !enabled || appearance.strength == 0 -> {
                drawn.remove(feature)
                "OFF"
            }
            feature in unavailable -> "UNSUPPORTED"
            feature in drawn -> "DRAWN"
            installed -> "READY"
            else -> try {
                install()
                "READY"
            } catch (error: Exception) {
                unavailable += feature
                detail = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
                HookEntry.log("GLASS_UNSUPPORTED $feature $detail")
                "UNSUPPORTED"
            } catch (error: LinkageError) {
                unavailable += feature
                detail = error.javaClass.simpleName
                HookEntry.log("GLASS_UNSUPPORTED $feature $detail")
                "UNSUPPORTED"
            }
        }
        publish(feature, state, detail)
    }

    private fun markDrawn(feature: String) {
        if (drawn.add(feature)) publish(feature, "DRAWN")
    }

    private fun publish(feature: String, state: String, detail: String = "") {
        if (reported.put(feature, state) == state) return
        if (state != "OFF") HookEntry.log("GLASS_${state} $feature build=${BuildConfig.VERSION_CODE}")
        worker.execute { HostStatus.reportFeature(app, feature, state, detail, BuildConfig.VERSION_CODE) }
    }

    private fun reportSurface(name: String, stage: GlassSurfaceStage) {
        val previous = surfaceStages[name]
        if (previous != null && previous >= stage) return
        surfaceStages[name] = stage
        HookEntry.log("GLASS_SURFACE ${stage.name} $name")
        worker.execute {
            HostStatus.reportFeature(app, GlassSurfaceStage.FEATURE_PREFIX + name, stage.name, "", BuildConfig.VERSION_CODE)
        }
    }

    private fun isNight(): Boolean = nightMode

    companion object {
        private val HOME_ACTIVITY_NAMES = setOf(
            "com.sec.android.app.launcher.Launcher",
            "com.sec.android.app.launcher.activities.LauncherActivity",
        )

        internal fun isExecutorIdle(executor: ThreadPoolExecutor): Boolean =
            executor.activeCount == 0 && executor.queue.isEmpty()

        internal fun isHomeActivity(name: String): Boolean = name in HOME_ACTIVITY_NAMES
    }
}

/** 一世代で有効になった機能だけを一度ずつ追加する。呼び出しはメインスレッドに限定する。 */
internal class QuickTileRegistration<T : Any> {
    private var owner: T? = null
    private var registered = 0

    fun attach(target: T) {
        owner = target
        registered = 0
    }

    fun retire() {
        owner = null
    }

    fun apply(target: T, options: GlassAppearance, install: () -> Unit) {
        val requested = mask(options)
        if (owner !== target || requested and registered.inv() == 0) return
        install()
        registered = registered or requested
    }

    companion object {
        fun enabled(options: GlassAppearance) = mask(options) != 0

        private fun mask(options: GlassAppearance): Int {
            if (options.strength <= 0) return 0
            return (if (options.quick) 1 else 0) or (if (options.systemSurfaces) 2 else 0) or
                (if (options.volume) 4 else 0)
        }
    }
}
