package net.ryuya_dev.galaxyglass.compat

import java.io.*
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 世代ごとの DexKit 探索結果をファイルロック付きで永続化するストア。
 *
 * OOM やプロセス終了で生じた `"interrupted"` 状態は上限回数（既定 3 回）まで再試行・回復でき、
 * 上限超過後はクラッシュループ防止のため終端 `"interrupted"` として固定する。
 */
class GenerationStore(
    private val directory: File,
    private val maxInterruptedAttempts: Int = DEFAULT_MAX_INTERRUPTED_ATTEMPTS,
    private val staleClaimTimeoutMs: Long = DEFAULT_STALE_CLAIM_TIMEOUT_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Result(val state: String, val bindings: Map<String, String?> = emptyMap())

    fun readExisting(generation: String): Result? {
        val file = File(directory, digest(generation) + ".bin")
        if (!file.exists()) return null
        val current = read(file) ?: return null
        if (current.state == "interrupted") {
            val attempts = current.bindings[KEY_ATTEMPTS]?.toIntOrNull() ?: 1
            if (attempts < maxInterruptedAttempts) return null
            return Result("interrupted")
        }
        return current
    }

    private fun <T> locked(generation: String, block: (File) -> T): T {
        // 別プロセスが同時にディレクトリを作成した場合に mkdirs() が false を返すケースを許容する。
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) {
            "Cache directory unavailable"
        }
        val key = digest(generation)
        return synchronized(
            locks.computeIfAbsent(File(directory, "$key.bin").absolutePath) { Any() },
        ) {
            FileChannel.open(
                    File(directory, "$key.lock").toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                )
                .use { channel ->
                    channel.lock().use { block(File(directory, "$key.bin")) }
                }
        }
    }

    fun readOrExplore(generation: String, explore: () -> Map<String, String?>): Result =
        locked(generation) { file ->
            var nextAttempt = 1
            read(file)?.let { existing ->
                if (existing.state != "interrupted") return@locked existing
                val previousAttempts = existing.bindings[KEY_ATTEMPTS]?.toIntOrNull() ?: 1
                if (previousAttempts >= maxInterruptedAttempts) {
                    return@locked Result("interrupted")
                }
                nextAttempt = previousAttempts + 1
            }
            // ネイティブ探索前に中断マーカーと試行回数を永続化し、連続異常終了時の無限ループを防ぐ。
            write(file, Result("interrupted", mapOf(KEY_ATTEMPTS to nextAttempt.toString())))
            val result =
                try {
                    Result("ready", explore())
                } catch (_: Exception) {
                    Result("failed")
                } catch (_: LinkageError) {
                    Result("native-unavailable")
                }
            write(file, result)
            result
        }

    data class ExternalClaim(val result: Result, val token: String?)

    /**
     * ホストプロセス側で探索を実行する際のクレームを発行する。
     * 実行中クレームは `staleClaimTimeoutMs` 経過まで排他され、経過後は上限回数まで再発行して回復できる。
     */
    fun beginExternal(generation: String): ExternalClaim =
        locked(generation) { file ->
            val now = clock()
            var nextAttempt = 1
            read(file)?.let { current ->
                if (current.state != "interrupted") {
                    return@locked ExternalClaim(current, null)
                }
                val previousAttempts = current.bindings[KEY_ATTEMPTS]?.toIntOrNull() ?: 1
                val claimedAt = current.bindings[KEY_CLAIMED_AT]?.toLongOrNull() ?: 0L
                val isStale = claimedAt <= 0L || (now - claimedAt) >= staleClaimTimeoutMs
                if (!isStale || previousAttempts >= maxInterruptedAttempts) {
                    return@locked ExternalClaim(Result("interrupted"), null)
                }
                nextAttempt = previousAttempts + 1
            }
            val token = java.util.UUID.randomUUID().toString()
            write(
                file,
                Result(
                    "interrupted",
                    mapOf(
                        KEY_CLAIM to token,
                        KEY_ATTEMPTS to nextAttempt.toString(),
                        KEY_CLAIMED_AT to now.toString(),
                    ),
                ),
            )
            ExternalClaim(Result("interrupted"), token)
        }

    /** 期限切れまたは不正なトークンの保持者が完了済み結果を上書きできないようにする。 */
    fun finishExternal(generation: String, token: String, result: Result): Boolean =
        locked(generation) { file ->
            require(result.state in setOf("ready", "failed", "native-unavailable"))
            val current = read(file) ?: return@locked false
            if (current.state != "interrupted" || current.bindings[KEY_CLAIM] != token)
                return@locked false
            write(file, result)
            true
        }

    /** 指定した現行世代以外の古いキャッシュファイル（`.bin` / `.lock` / `.tmp`）を削除する。 */
    fun pruneExcept(activeGenerations: Set<String>): Int {
        if (!directory.isDirectory) return 0
        val keepDigests = activeGenerations.map(::digest).toSet()
        var deleted = 0
        synchronized(locks.computeIfAbsent(directory.absolutePath + "#gc") { Any() }) {
            for (entry in directory.listFiles().orEmpty()) {
                val name = entry.name
                val prefix = when {
                    name.endsWith(".bin.tmp") -> name.removeSuffix(".bin.tmp")
                    name.endsWith(".bin") -> name.removeSuffix(".bin")
                    name.endsWith(".lock") -> name.removeSuffix(".lock")
                    else -> continue
                }
                if (prefix !in keepDigests && entry.delete()) {
                    deleted++
                }
            }
        }
        return deleted
    }

    /**
     * 対象パッケージのベース世代（APK/モジュール/Fingerprint）が切り替わった際に
     * 旧世代の feature キャッシュを一括掃除する。
     */
    fun pruneForBaseGeneration(baseGeneration: String): Int {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) {
            "Cache directory unavailable"
        }
        var deleted = 0
        synchronized(locks.computeIfAbsent(directory.absolutePath + "#base_gc") { Any() }) {
            val marker = File(directory, BASE_GENERATION_MARKER)
            val current = runCatching { if (marker.isFile) marker.readText(Charsets.UTF_8) else null }.getOrNull()
            if (current == baseGeneration) return@synchronized
            for (entry in directory.listFiles().orEmpty()) {
                val name = entry.name
                if (name == BASE_GENERATION_MARKER || name == "$BASE_GENERATION_MARKER.tmp") continue
                if (name.endsWith(".bin") || name.endsWith(".lock") || name.endsWith(".tmp")) {
                    if (entry.delete()) deleted++
                }
            }
            val pending = File(directory, "$BASE_GENERATION_MARKER.tmp")
            FileOutputStream(pending).use { out ->
                out.write(baseGeneration.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            moveAtomically(pending, marker)
        }
        return deleted
    }

    /** 破損結果は外部に返さず、ロック下で再読込してから同一世代を再生成する。 */
    private fun read(file: File): Result? {
        if (!file.exists()) return null
        return try {
            check(file.length() <= MAX_BYTES)
            decode(file.readBytes())
        } catch (_: Exception) {
            null
        }
    }

    private fun write(file: File, result: Result) {
        val bytes = encode(result)
        val pending = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(pending).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        moveAtomically(pending, file)
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    companion object {
        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
        const val MAX_BYTES = 16 * 1024 * 1024
        const val DEFAULT_MAX_INTERRUPTED_ATTEMPTS = 3
        const val DEFAULT_STALE_CLAIM_TIMEOUT_MS = 120_000L
        private const val MAGIC = 0x4f554431
        private const val KEY_CLAIM = "claim"
        private const val KEY_ATTEMPTS = "attempts"
        private const val KEY_CLAIMED_AT = "claimedAt"
        private const val BASE_GENERATION_MARKER = ".base_generation"

        fun digest(value: String): String {
            val bytes =
                MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            val hex = "0123456789abcdef"
            val output = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val byte = bytes[i].toInt() and 255
                output[i * 2] = hex[byte ushr 4]
                output[i * 2 + 1] = hex[byte and 15]
            }
            return output.concatToString()
        }

        fun encode(result: Result): ByteArray =
            ByteArrayOutputStream()
                .also { bytes ->
                    GZIPOutputStream(bytes).use { gzip ->
                        DataOutputStream(gzip).use { out ->
                            require(result.bindings.size <= 40_000)
                            out.writeInt(MAGIC)
                            out.writeUTF(result.state)
                            out.writeInt(result.bindings.size)
                            for ((key, value) in result.bindings.toSortedMap()) {
                                require(key.length <= 4096 && (value?.length ?: 0) <= 4096)
                                out.writeUTF(key)
                                out.writeBoolean(value != null)
                                if (value != null) out.writeUTF(value)
                            }
                        }
                    }
                }
                .toByteArray()

        fun decode(bytes: ByteArray): Result {
            require(bytes.size <= MAX_BYTES)
            // 展開サイズの上限を検証してから読み出す（Java オブジェクト逆直列化は使用しない）。
            val expanded =
                GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(out.size() + count <= MAX_BYTES)
                        out.write(buffer, 0, count)
                    }
                    out.toByteArray()
                }
            return DataInputStream(ByteArrayInputStream(expanded)).use { input ->
                require(input.readInt() == MAGIC)
                val state = input.readUTF()
                require(state in setOf("ready", "failed", "interrupted", "native-unavailable"))
                val count = input.readInt()
                require(count in 0..40_000)
                val map = linkedMapOf<String, String?>()
                repeat(count) {
                    val key = input.readUTF()
                    require(key.length <= 4096 && !map.containsKey(key))
                    val value = if (input.readBoolean()) input.readUTF() else null
                    require((value?.length ?: 0) <= 4096)
                    map[key] = value
                }
                require(input.available() == 0)
                Result(state, map)
            }
        }
    }
}
