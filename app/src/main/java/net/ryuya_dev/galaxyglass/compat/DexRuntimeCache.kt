package net.ryuya_dev.galaxyglass.compat

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import net.ryuya_dev.galaxyglass.BackgroundExecutors
import net.ryuya_dev.galaxyglass.HookEntry
import org.luckypray.dexkit.DexKitBridge
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/**
 * 機能別 DexKit 探索結果の永続・インメモリキャッシュ。
 *
 * キャッシュヒット時はインメモリまたは永続ストアから即座に結果を返し、重複 Binder 呼び出しを抑止する。
 * メインスレッド上の初回キャッシュミス時は同期スキャンせずバックグラウンドワーカーへ逃がし ANR を防ぐ。
 */
object DexRuntimeCache {
    /** メインスレッド上で初回探索がバックグラウンドへ委譲されたことを示す非致命例外。 */
    class PendingDiscoveryException(rule: String) :
        IllegalStateException("DexKit discovery deferred to background worker: $rule")

    @Volatile private var hostContext: Context? = null
    private val memoryProofs = ConcurrentHashMap<Pair<String, String>, Map<String, String?>>()
    private val inFlight = mutableMapOf<Pair<String, String>, MutableSet<() -> Unit>>()
    private val worker by lazy { BackgroundExecutors.serial("DexRuntimeDiscovery", daemon = true) }

    /** テスト用のメインスレッド判定フック。実機では Looper 比較を使用する。 */
    @Volatile
    internal var mainThreadCheck: () -> Boolean = {
        runCatching { Looper.getMainLooper() === Looper.myLooper() }.getOrDefault(false)
    }

    /** テスト用のワーカー差し替えフック。 */
    @Volatile
    internal var workerOverride: Executor? = null

    fun configure(context: Context) {
        hostContext = context
    }

    /** ホストプロセスの APK パスを返す。未構成時は null。 */
    fun hostApkPath(): String? = hostContext?.applicationInfo?.sourceDir

    /** 旧世代が探索権を保持したまま次の世代が同じ機能の探索を始めないようにする。 */
    internal fun isIdle(): Boolean = synchronized(inFlight) { inFlight.isEmpty() }

    internal fun retire() {
        hostContext = null
        synchronized(inFlight) { inFlight.clear() }
        worker.shutdown()
    }

    /** テスト用にインメモリキャッシュと実行中状態を初期化する。 */
    internal fun clearForTest() {
        memoryProofs.clear()
        synchronized(inFlight) { inFlight.clear() }
    }

    /**
     * キャッシュ付きで機能別 DexKit 探索を行う。
     * メインスレッド上の初回キャッシュミス時はバックグラウンド解析を予約し `null` を返す。
     */
    fun queryOrWarmup(
        apk: String,
        rule: String,
        onReady: (() -> Unit)? = null,
        block: (DexKitBridge) -> Map<String, String?>,
    ): Map<String, String?>? = runOffMainOrSync(apk, rule, null, onReady) {
        discover(apk, rule, block)
    }

    fun query(
        apk: String,
        rule: String,
        block: (DexKitBridge) -> Map<String, String?>,
    ): Map<String, String?> = queryOrWarmup(apk, rule, block = block) ?: throw PendingDiscoveryException(rule)

    private fun discover(
        apk: String,
        rule: String,
        block: (DexKitBridge) -> Map<String, String?>,
    ): Map<String, String?> {
        val context = checkNotNull(hostContext) { "Discovery cache not configured" }
        val uri = Uri.parse("content://${DexKitConfig.MODULE_ID}.dexkit/ready")
        val request =
            Bundle().apply {
                putString("apk", apk)
                putString("rule", rule)
            }
        val start =
            checkNotNull(
                callUnstableProvider(context, uri, "feature_begin", context.packageName, request)
            ) { "DexKit provider unavailable" }
        val token = start.getString("token")
        val result = if (token == null) {
            GenerationStore.decode(checkNotNull(start.getByteArray("snapshot")))
        } else exploreAndFinish(context, uri, apk, rule, token, block)
        check(result.state == "ready") { "Discovery unavailable for this version: ${result.state}" }
        return result.bindings
    }

    private fun exploreAndFinish(
        context: Context,
        uri: Uri,
        apk: String,
        rule: String,
        token: String,
        block: (DexKitBridge) -> Map<String, String?>,
    ): GenerationStore.Result {
        val explored =
            try {
                DexKitNative.load()
                DexKitBridge.create(apk).use { bridge ->
                    bridge.setThreadNum(2)
                    GenerationStore.Result("ready", block(bridge))
                }
            } catch (_: Exception) {
                GenerationStore.Result("failed")
            } catch (_: LinkageError) {
                GenerationStore.Result("native-unavailable")
            }
        val bytes = GenerationStore.encode(explored)
        check(bytes.size <= 512 * 1024) { "Feature result too large" }
        val finishRequest =
            Bundle().apply {
                putString("apk", apk)
                putString("rule", rule)
                putString("token", token)
                putByteArray("snapshot", bytes)
            }
        val saved =
            callUnstableProvider(context, uri, "feature_finish", context.packageName, finishRequest)
        check(saved?.getBoolean("saved") == true) { "Discovery claim changed" }
        return explored
    }

    /** プロバイダー再起動時にホストプロセスが道連れ終了しないよう、不安定クライアントで IPC 呼び出しを行う。 */
    internal fun callUnstableProvider(
        context: Context,
        uri: Uri,
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle? {
        val client = context.contentResolver.acquireUnstableContentProviderClient(uri) ?: return null
        return try {
            client.call(method, arg, extras)
        } finally {
            runCatching { client.close() }
        }
    }

    /** メモリにない場合は永続キャッシュの照会から保存までをまとめて委譲する。 */
    internal fun runOffMainOrSync(
        apk: String,
        rule: String,
        cached: Map<String, String?>?,
        onReady: (() -> Unit)? = null,
        discover: () -> Map<String, String?>,
    ): Map<String, String?>? {
        val key = apk to rule
        memoryProofs[key]?.let { return it }
        if (cached != null) return cached.also { memoryProofs[key] = it }
        val defer = mainThreadCheck()
        synchronized(inFlight) {
            memoryProofs[key]?.let { return it }
            inFlight[key]?.let { listeners ->
                if (onReady != null) listeners.add(onReady)
                return null
            }
            inFlight[key] = mutableSetOf<() -> Unit>().apply {
                if (defer && onReady != null) add(onReady)
            }
        }
        fun resolve(): Map<String, String?> {
            try {
                return discover().also { memoryProofs[key] = it }
            } finally {
                val listeners = synchronized(inFlight) { inFlight.remove(key) }
                if (memoryProofs.containsKey(key)) listeners?.forEach { listener ->
                    BackgroundExecutors.protect({ error ->
                        HookEntry.log("DEX_RUNTIME_CALLBACK_FAILED ${error.javaClass.simpleName}")
                    }, listener)
                }
            }
        }
        if (!defer) return resolve()
        try {
            (workerOverride ?: worker).execute {
                BackgroundExecutors.protect({ error ->
                    HookEntry.log("DEX_RUNTIME_WARMUP_FAILED rule=$rule ${error.javaClass.simpleName}")
                }) { resolve() }
            }
        } catch (error: java.util.concurrent.RejectedExecutionException) {
            synchronized(inFlight) { inFlight.remove(key) }
            throw error
        }
        return null
    }

    fun list(values: Map<String, String?>, key: String): List<String> =
        (0 until (values["$key.count"]?.toInt() ?: 0)).map { checkNotNull(values["$key.$it"]) }

    fun putList(values: MutableMap<String, String?>, key: String, list: List<String>) {
        values["$key.count"] = list.size.toString()
        list.forEachIndexed { index, value -> values["$key.$index"] = value }
    }
}
