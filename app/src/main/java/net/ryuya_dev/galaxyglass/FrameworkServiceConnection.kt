package net.ryuya_dev.galaxyglass

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/** 設定アプリ側で API 102 のサービス接続と適用範囲を管理する。 */
object FrameworkServiceConnection {
    private const val TAG = "GalaxyGlassBinder"
    private val registered = AtomicBoolean()
    private val connectionListeners = CopyOnWriteArraySet<() -> Unit>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var currentService: XposedService? = null

    enum class ScopeState { COUNT, REQUESTED, APPROVED, DISCONNECTED, FAILED }
    data class ScopeResult(
        val state: ScopeState,
        val applied: Int = 0,
        val total: Int = 0,
        val riskyPackages: List<String> = emptyList(),
        // 読み取りに失敗した場合は、空のスコープと区別して確認履歴を維持する。
        val scopeAvailable: Boolean = false,
    )
    private val worker by lazy {
        BackgroundExecutors.serial("XposedServiceMetadata", daemon = true)
    }

    fun addConnectionListener(listener: () -> Unit) {
        connectionListeners.add(listener)
    }

    fun removeConnectionListener(listener: () -> Unit) {
        connectionListeners.remove(listener)
    }

    fun register(context: Context) {
        DexSymbols.configure(context)
        if (!registered.compareAndSet(false, true)) return
        val app = context.applicationContext
        val applicationId = app.packageName
        XposedServiceHelper.registerListener(
            object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    currentService = service
                    // Vector のプロバイダーへの応答を遅らせないよう、通知とサービス照会を別々に予約する。
                    main.post {
                        if (currentService === service) connectionListeners.forEach { it() }
                    }
                    worker.execute {
                        try {
                            val api = service.apiVersion
                            val framework = service.frameworkName
                            val version = service.frameworkVersionCode
                            if (currentService === service && HostStartupGate.unlocked(app)) {
                                publishRemotePreferences(app, service)
                                // 設定画面が開いていれば接続通知を受けた画面側の照会で整理する。
                                if (connectionListeners.isEmpty()) {
                                    pruneObsoleteSystemScopes(app, service, ApplicationGlassTargets.packages(app.packageManager))
                                }
                            }
                            Log.i(
                                TAG,
                                "CONNECTED $applicationId api=$api framework=$framework version=$version",
                            )
                        } catch (error: RuntimeException) {
                            Log.w(TAG, "METADATA_UNAVAILABLE $applicationId", error)
                        }
                    }
                    if (!HostStartupGate.unlocked(app) && app is Application) {
                        main.post {
                            HostStartupGate.whenUnlocked(app) { publishApplicationGlassConfig(app) }
                        }
                    }
                }

                override fun onServiceDied(service: XposedService) {
                    if (currentService === service) {
                        currentService = null
                        main.post {
                            if (currentService == null) connectionListeners.forEach { it() }
                        }
                    }
                    Log.w(TAG, "DISCONNECTED $applicationId")
                }
            },
        )
    }

    fun publishApplicationGlassConfig(context: Context) {
        val app = context.applicationContext
        worker.execute {
            val service = currentService ?: return@execute
            if (!HostStartupGate.unlocked(app)) return@execute
            runCatching { publishRemotePreferences(app, service) }
                .onFailure { Log.w(TAG, "APP_GLASS_CONFIG_UNAVAILABLE", it) }
        }
    }

    private fun publishRemotePreferences(context: Context, service: XposedService) {
        val local = context.getSharedPreferences(ConfigProvider.PREFS, Context.MODE_PRIVATE)
        val remote = service.getRemotePreferences(ApplicationGlassConfig.REMOTE)
        check(ApplicationGlassConfig.publish(local, remote)) { "Application appearance settings were not saved" }
        Log.i(TAG, "APP_GLASS_CONFIG_SYNCED")
    }

    /**
     * 旧バージョンの全システムアプリ登録で混入した常駐バックグラウンドデーモンを
     * 公式 libxposed API（removeScope）でスコープから整理し、メモリ消費を削減する。
     */
    private fun pruneObsoleteSystemScopes(
        context: Context,
        service: XposedService,
        desired: List<String>,
    ): Set<String> {
        val scoped = service.scope.toSet()
        runCatching {
            val pm = context.packageManager
            val appFlags = PackageManager.ApplicationInfoFlags.of(0L)
            val obsolete =
                ApplicationGlassTargets.obsoleteScopedPackages(scoped, desired) { pkg ->
                    val info =
                        try {
                            pm.getApplicationInfo(pkg, appFlags)
                        } catch (_: PackageManager.NameNotFoundException) {
                            return@obsoleteScopedPackages true
                        }
                    ApplicationGlassTargets.shouldPruneScopedPackage(info)
                }
            if (obsolete.isEmpty()) return scoped
            service.removeScope(obsolete)
            Log.i(TAG, "APP_GLASS_SCOPE_PRUNED count=${obsolete.size}")
        }.onFailure { Log.w(TAG, "APP_GLASS_SCOPE_PRUNE_UNAVAILABLE", it) }
        return service.scope.toSet()
    }

    private fun scopeResult(state: ScopeState, desired: List<String>, scoped: Set<String>) = ScopeResult(
        state = state,
        applied = desired.count(scoped::contains),
        total = desired.size,
        riskyPackages = ApplicationGlassTargets.riskyScopedPackages(scoped),
        scopeAvailable = true,
    )

    /** 承認待ちや操作の失敗中にも外部でスコープが変わり得るため、結果通知時に読み直す。 */
    private fun readScopeResult(service: XposedService, desired: List<String>, state: ScopeState): ScopeResult {
        if (currentService !== service) return ScopeResult(ScopeState.DISCONNECTED)
        return runCatching { scopeResult(state, desired, service.scope.toSet()) }
            .getOrElse {
                Log.w(TAG, "APP_GLASS_SCOPE_READ_UNAVAILABLE", it)
                ScopeResult(ScopeState.FAILED)
            }
    }

    fun applicationScope(context: Context, request: Boolean, result: (ScopeResult) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val service = currentService
            if (service == null) {
                result(ScopeResult(ScopeState.DISCONNECTED))
                return@execute
            }
            var desired = emptyList<String>()
            runCatching {
                desired = ApplicationGlassTargets.packages(app.packageManager)
                val scoped = pruneObsoleteSystemScopes(app, service, desired)
                val missing = desired.filterNot(scoped::contains)
                if (!request || missing.isEmpty()) {
                    result(scopeResult(ScopeState.COUNT, desired, scoped))
                    return@runCatching
                }
                publishRemotePreferences(app, service)
                result(scopeResult(ScopeState.REQUESTED, desired, scoped))
                service.requestScope(missing, object : XposedService.OnScopeEventListener {
                    override fun onScopeRequestApproved(approved: MutableList<String>) {
                        worker.execute { result(readScopeResult(service, desired, ScopeState.APPROVED)) }
                    }

                    override fun onScopeRequestFailed(message: String) {
                        Log.i(TAG, "APP_GLASS_SCOPE_NOT_APPROVED")
                        worker.execute { result(readScopeResult(service, desired, ScopeState.FAILED)) }
                    }
                })
            }.onFailure {
                Log.w(TAG, "APP_GLASS_SCOPE_UNAVAILABLE", it)
                result(readScopeResult(service, desired, ScopeState.FAILED))
            }
        }
    }

    fun removeRiskyScopes(context: Context, packages: List<String>, result: (ScopeResult) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val service = currentService
            if (service == null) {
                result(ScopeResult(ScopeState.DISCONNECTED))
                return@execute
            }
            val targets = ApplicationGlassTargets.riskyScopedPackages(packages)
            val removed = runCatching {
                if (targets.isNotEmpty()) service.removeScope(targets)
            }.onFailure { Log.w(TAG, "APP_GLASS_SCOPE_REMOVE_FAILED", it) }
            val desired = runCatching { ApplicationGlassTargets.packages(app.packageManager) }
                .onFailure { Log.w(TAG, "APP_GLASS_SCOPE_UNAVAILABLE", it) }
            val state = if (removed.isSuccess && desired.isSuccess) ScopeState.COUNT else ScopeState.FAILED
            val latest = readScopeResult(service, desired.getOrDefault(emptyList()), state)
            // 一部だけ解除された場合も、残ったアプリを表示して再試行できるようにする。
            result(if (latest.riskyPackages.any { it in targets }) latest.copy(state = ScopeState.FAILED) else latest)
        }
    }
}
