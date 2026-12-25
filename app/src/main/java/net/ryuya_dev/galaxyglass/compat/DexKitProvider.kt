package net.ryuya_dev.galaxyglass.compat

import net.ryuya_dev.galaxyglass.BuildConfig
import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.*
import net.ryuya_dev.galaxyglass.BackgroundExecutors
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/** 探索対象はモジュール側の固定リストから選び、外部指定のパスやクエリを使用しない。 */
class DexKitProvider : ContentProvider() {
    private data class Target(val pkg: String, val generation: String, val files: List<File>)
    private var compressed: Pair<List<String>, ByteArray>? = null
    private val worker = BackgroundExecutors.serial("DexKitFirstStartup")
    private val results = ConcurrentHashMap<String, Pair<String, GenerationStore.Result>>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val discoveryStarts = java.util.concurrent.atomic.AtomicInteger()

    override fun onCreate(): Boolean {
        // メインスレッド起動を阻害しないよう、初期リフレッシュと旧世代 GC はバックグラウンドで非同期実行する。
        worker.execute {
            BackgroundExecutors.protect(::reportFailure) { refresh() }
        }
        return true
    }

    private fun catalog(): JSONObject =
        requireNotNull(context).assets.open("oneui-dexkit-profiles.json").bufferedReader()
            .use { JSONObject(it.readText()) }

    private fun identity(pkg: String): Pair<String, List<File>>? =
        try {
            val c = context!!
            val info = c.packageManager.getApplicationInfo(pkg, 0)
            val version = c.packageManager.getPackageInfo(pkg, 0)
            val paths = (listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()).map(::File)
            val moduleVersion = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode
            val key =
                buildIdentityKey(
                    schema = DexKitConfig.SCHEMA,
                    moduleVersion = moduleVersion,
                    profileHash = DexKitConfig.PROFILE_HASH,
                    sdkInt = Build.VERSION.SDK_INT,
                    fingerprint = Build.FINGERPRINT,
                    pkg = pkg,
                    targetVersion = version.longVersionCode,
                    lastUpdateTime = version.lastUpdateTime,
                    pathEntries = paths.map { "${it.path}:${it.length()}:${it.lastModified()}" },
                )
            key to paths
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }

    private fun reportFailure(error: Throwable) {
        android.util.Log.w("GalaxyGlassTools", "DEXKIT_REFRESH_FAILED ${error.javaClass.simpleName}")
    }

    private fun refresh(): List<Target> {
        val targets = DexKitConfig.targetPackagesForSdk(Build.VERSION.SDK_INT).mapNotNull { pkg ->
            identity(pkg)?.let { (generation, files) -> Target(pkg, generation, files) }
        }
        val batch = targets.filter { results[it.pkg]?.first != it.generation && pending.add(it.generation) }
        if (batch.isNotEmpty()) worker.execute {
            // 永続キャッシュだけで揃う場合は JSON 自体を読み込まない。
            val profiles by lazy(LazyThreadSafetyMode.NONE) { catalog().getJSONArray("profiles") }
            for ((pkg, generation, files) in batch) {
                refreshGeneration(
                    load = {
                        val store = GenerationStore(File(context!!.filesDir, "dexkit-bindings/$pkg"))
                        val result = store.readExisting(generation) ?: store.readOrExplore(generation) {
                            discoveryStarts.incrementAndGet()
                            val selected = selectProfilesForPackage(profiles, pkg, Build.VERSION.SDK_INT)
                            DexKitEngine.explore(files.first(), selected)
                        }
                        store.pruneExcept(setOf(generation))
                        result
                    },
                    publish = { results[pkg] = generation to it },
                    complete = {
                        pending.remove(generation)
                        val app = requireNotNull(context)
                        app.contentResolver.notifyChange(Uri.parse("content://${app.packageName}.dexkit/ready"), null)
                    },
                    failure = ::reportFailure,
                )
            }
        }
        return targets
    }

    @Synchronized
    private fun snapshot(targets: List<Target>): ByteArray? {
        val generations = targets.map { it.generation }
        compressed?.takeIf { it.first == generations }?.let { return it.second }
        val ready = targets.map { target ->
            results[target.pkg]?.takeIf { it.first == target.generation }?.second ?: return null
        }
        val merged = linkedMapOf<String, String?>()
        for ((index, target) in targets.withIndex()) {
            val pkg = target.pkg
            val result = ready[index]
            val data = if (result.state == "ready") result.bindings
                else DexKitConfig.CLASSES_BY_TARGET[pkg].orEmpty().associate { "C:$it" to null }
            DexRuntimeCache.putList(merged, "$pkg|paths", target.files.map { it.path })
            for ((key, value) in data) merged["$pkg|$key"] = value
        }
        val bytes = GenerationStore.encode(GenerationStore.Result("ready", merged))
        check(bytes.size <= 512 * 1024) { "Binding bundle too large" }
        compressed = generations to bytes
        return bytes
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val uid = Binder.getCallingUid()
        val own = uid == context!!.applicationInfo.uid
        if (method == "status") {
            require(own || uid == 2000 || uid == 0) { "Status caller unavailable" }
            refresh()
            return Bundle().apply {
                putString("state", if (pending.isEmpty()) "idle" else "preparing")
                putInt("completed", results.size)
                putInt("discoveryStarts", discoveryStarts.get())
                for ((pkg, value) in results) {
                    putString(pkg, value.second.state)
                    putInt("$pkg.unresolved", value.second.bindings.values.count { it == null })
                }
            }
        }
        require(
            method in setOf("bindings", "feature_begin", "feature_finish") &&
                arg != null &&
                (own || arg in DexKitConfig.HOSTS),
        ) {
            "Unsupported request"
        }
        require(own || context!!.packageManager.getPackagesForUid(uid).orEmpty().contains(arg)) {
            "Host UID mismatch"
        }
        if (method.startsWith("feature_")) return feature(method, checkNotNull(extras))
        val bytes = snapshot(refresh())
        return Bundle().apply {
            putInt("moduleVersion", BuildConfig.VERSION_CODE)
            putBoolean("ready", bytes != null)
            if (bytes != null) putByteArray("snapshot", bytes)
        }
    }

    /** 許可済みの機能とインストール済みの対象 APK だけに探索を許可する。 */
    private fun feature(method: String, request: Bundle): Bundle {
        val rule = checkNotNull(request.getString("rule"))
        require(rule.length <= 4096 && DexKitConfig.FEATURE_PREFIXES.any { rule.startsWith(it) }) {
            "Unrecognized feature rule"
        }
        val apk = checkNotNull(request.getString("apk"))
        val sources =
            DexKitConfig.TARGETS.mapNotNull { pkg ->
                identity(pkg)?.let { Triple(pkg, it.first, it.second) }
            }
        val source =
            sources.singleOrNull { (_, _, files) -> files.any { it.path == apk } }
                ?: throw SecurityException("Feature APK is not an installed target")
        val generation = source.second + "|feature=" + rule
        val response = Bundle()
        BackgroundExecutors.protect({ error ->
            reportFailure(error)
            response.clear()
            if (method == "feature_begin") {
                response.putByteArray("snapshot", GenerationStore.encode(GenerationStore.Result("failed")))
            } else response.putBoolean("saved", false)
        }) {
            val store = GenerationStore(File(context!!.filesDir, "dexkit-features/${source.first}"))
            store.pruneForBaseGeneration(source.second)
            if (method == "feature_begin") {
                val claim = store.beginExternal(generation)
                val bytes = GenerationStore.encode(claim.result)
                check(bytes.size <= 512 * 1024)
                claim.token?.let { response.putString("token", it) }
                response.putByteArray("snapshot", bytes)
            } else {
                val bytes = checkNotNull(request.getByteArray("snapshot"))
                require(bytes.size <= 512 * 1024)
                val token = checkNotNull(request.getString("token"))
                response.putBoolean("saved", store.finishExternal(generation, token, GenerationStore.decode(bytes)))
            }
        }
        return response
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ): Int = throw UnsupportedOperationException()

    companion object {
        /** 保存やロックに失敗しても、終端状態の公開後に待機側を一度だけ起こす。 */
        internal fun refreshGeneration(
            load: () -> GenerationStore.Result,
            publish: (GenerationStore.Result) -> Unit,
            complete: () -> Unit,
            failure: (Throwable) -> Unit,
        ) {
            try {
                var result = GenerationStore.Result("failed")
                BackgroundExecutors.protect(failure) { result = load() }
                publish(result)
            } finally {
                BackgroundExecutors.protect(failure, complete)
            }
        }

        /** 世代識別キーを `|` 区切り欠落なく構築する純粋関数。 */
        internal fun buildIdentityKey(
            schema: Int,
            moduleVersion: Long,
            profileHash: String,
            sdkInt: Int,
            fingerprint: String,
            pkg: String,
            targetVersion: Long,
            lastUpdateTime: Long,
            pathEntries: List<String>,
        ): String =
            (listOf(
                schema.toString(),
                moduleVersion.toString(),
                profileHash,
                sdkInt.toString(),
                fingerprint,
                pkg,
                targetVersion.toString(),
                lastUpdateTime.toString(),
            ) + pathEntries).joinToString("|")

        /**
         * 指定パッケージ・SDK に対応するプロファイル一覧を抽出する。
         * 完全一致する SDK プロファイルが無い場合（SDK 35/36/38+ 等）は、対象パッケージの
         * 最も近い既存プロファイルを選択してクラス存在ベースで解決させる。
         */
        internal fun selectProfilesForPackage(
            profiles: JSONArray,
            pkg: String,
            sdkInt: Int,
        ): List<JSONObject> {
            val entries = (0 until profiles.length()).map { i ->
                val profile = profiles.getJSONObject(i)
                profile.getString("package") to profile.getInt("sdk")
            }
            return selectProfileIndices(entries, pkg, sdkInt).map { profiles.getJSONObject(it) }
        }

        /** JVM 単体テスト可能な純粋プロファイル選択ロジック。 */
        internal fun selectProfileIndices(
            entries: List<Pair<String, Int>>,
            pkg: String,
            sdkInt: Int,
        ): List<Int> {
            val forPackage = entries.withIndex().filter { it.value.first == pkg }
            if (forPackage.isEmpty()) return emptyList()
            val exact = forPackage.filter { it.value.second == sdkInt }
            if (exact.isNotEmpty()) return exact.map { it.index }
            val closestSdk = forPackage.minBy { kotlin.math.abs(it.value.second - sdkInt) }.value.second
            return forPackage.filter { it.value.second == closestSdk }.map { it.index }
        }
    }
}
