package net.ryuya_dev.galaxyglass.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

class GenerationStoreAndRuntimeCacheTest {
    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("galaxy-glass-dexkit-test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun corruptBindingsAndFeatureClaimsRecoverInTheSameGeneration() = withTempDir { dir ->
        val store = GenerationStore(dir)
        val key = "same-generation"
        val file = File(dir, GenerationStore.digest(key) + ".bin")
        file.writeText("corrupt")
        assertNull(store.readExisting(key))
        assertEquals("ready", store.readOrExplore(key) { mapOf("a" to "b") }.state)
        assertEquals("b", store.readExisting(key)?.bindings?.get("a"))
        file.writeBytes(file.readBytes().take(9).toByteArray())
        val claim = store.beginExternal(key)
        assertNotNull(claim.token)
        assertTrue(store.finishExternal(key, claim.token!!, GenerationStore.Result("ready", mapOf("a" to "c"))))
        assertEquals("c", store.readExisting(key)?.bindings?.get("a"))
    }

    @Test
    fun storageFailureAndLinkageErrorsAreContainedAtTheWorkerBoundary() = withTempDir { dir ->
        val invalid = File(dir, "not-a-directory").apply { writeText("x") }
        val failures = mutableListOf<Throwable>()
        val events = mutableListOf<String>()
        fun refresh(load: () -> GenerationStore.Result) {
            DexKitProvider.refreshGeneration(load, { events += it.state }, { events += "notify" }, { failures += it })
        }
        refresh { GenerationStore(invalid).readOrExplore("generation") { error("探索を開始しない") } }
        refresh { throw UnsatisfiedLinkError() }
        refresh { GenerationStore.Result("ready") }
        assertEquals(listOf("failed", "notify", "failed", "notify", "ready", "notify"), events)
        assertEquals(2, failures.size)
        assertTrue(failures[0] is IllegalStateException)
        assertTrue(failures[1] is LinkageError)
    }

    @Test
    fun mainThreadDefersProviderAccessBeforeContextIsRequired() {
        val check = DexRuntimeCache.mainThreadCheck
        val worker = DexRuntimeCache.workerOverride
        val queued = mutableListOf<Runnable>()
        try {
            DexRuntimeCache.clearForTest()
            DexRuntimeCache.mainThreadCheck = { true }
            DexRuntimeCache.workerOverride = Executor { queued += it }
            assertNull(DexRuntimeCache.queryOrWarmup("apk", DexKitConfig.QUICK_TILES_RULE) {
                error("メインスレッドでの探索")
            })
            assertEquals(1, queued.size)
        } finally {
            DexRuntimeCache.clearForTest()
            DexRuntimeCache.workerOverride = worker
            DexRuntimeCache.mainThreadCheck = check
        }
    }

    @Test
    fun interruptedEntriesRecoverUpToLimitThenBecomeTerminal() = withTempDir { dir ->
        val store = GenerationStore(dir, maxInterruptedAttempts = 3)
        try {
            store.readOrExplore("gen-recover") { throw AssertionError("simulated kill") }
        } catch (_: AssertionError) {}
        assertNull(store.readExisting("gen-recover"))
        val recovered = store.readOrExplore("gen-recover") { mapOf("cls" to "Actual") }
        assertEquals("ready", recovered.state)
        assertEquals("Actual", recovered.bindings["cls"])

        repeat(3) {
            try {
                store.readOrExplore("gen-loop") { throw AssertionError("repeated kill") }
            } catch (_: AssertionError) {}
        }
        assertEquals("interrupted", store.readExisting("gen-loop")?.state)
        assertEquals("interrupted", store.readOrExplore("gen-loop") { error("must not retry") }.state)
    }

    @Test
    fun externalClaimRecoversAfterStaleTimeoutAndRejectsExpiredToken() = withTempDir { dir ->
        var now = 10_000L
        val store = GenerationStore(dir, maxInterruptedAttempts = 3, staleClaimTimeoutMs = 60_000L) { now }
        val firstToken = store.beginExternal("v1").token!!

        now += 15_000L
        assertNull(store.beginExternal("v1").token)

        now += 50_000L
        val secondToken = store.beginExternal("v1").token!!
        assertFalse(store.finishExternal("v1", firstToken, GenerationStore.Result("ready")))
        assertTrue(store.finishExternal("v1", secondToken, GenerationStore.Result("ready", mapOf("a" to "b"))))
        assertEquals("ready", store.readExisting("v1")?.state)
    }

    @Test
    fun oldGenerationGcPrunesStaleBindingAndFeatureFiles() = withTempDir { dir ->
        val store = GenerationStore(dir)
        store.readOrExplore("old") { mapOf("k" to "1") }
        store.readOrExplore("current") { mapOf("k" to "2") }
        assertTrue(store.pruneExcept(setOf("current")) >= 1)
        assertNull(store.readExisting("old"))
        assertEquals("2", store.readExisting("current")?.bindings?.get("k"))

        val featureStore = GenerationStore(File(dir, "features"))
        featureStore.pruneForBaseGeneration("base-1")
        featureStore.readOrExplore("base-1|feature=f") { mapOf("x" to "y") }
        assertEquals(0, featureStore.pruneForBaseGeneration("base-1"))
        assertNotNull(featureStore.readExisting("base-1|feature=f"))
        assertTrue(featureStore.pruneForBaseGeneration("base-2") >= 1)
        assertNull(featureStore.readExisting("base-1|feature=f"))
    }

    @Test
    fun dexRuntimeCacheAvoidsMainThreadSyncScanAndDeduplicatesInMemory() {
        DexRuntimeCache.clearForTest()
        val prevMainCheck = DexRuntimeCache.mainThreadCheck
        val prevWorker = DexRuntimeCache.workerOverride
        try {
            val queued = mutableListOf<Runnable>()
            val scanCount = AtomicInteger(0)
            DexRuntimeCache.mainThreadCheck = { true }
            DexRuntimeCache.workerOverride = Executor { queued += it }

            val first = DexRuntimeCache.runOffMainOrSync("/system/SystemUI.apk", DexKitConfig.QUICK_TILES_RULE, null) {
                scanCount.incrementAndGet()
                mapOf("simBar" to "ResolvedSimBar")
            }
            assertNull(first)
            assertEquals(0, scanCount.get())
            assertEquals(1, queued.size)

            // 二重呼び出しでも重複ジョブを積まない。
            assertNull(
                DexRuntimeCache.runOffMainOrSync("/system/SystemUI.apk", DexKitConfig.QUICK_TILES_RULE, null) {
                    error("duplicate scan")
                },
            )
            assertEquals(1, queued.size)

            queued.removeAt(0).run()
            assertEquals(1, scanCount.get())

            // 完了後はインメモリキャッシュから即座に返却される。
            val hit = DexRuntimeCache.runOffMainOrSync("/system/SystemUI.apk", DexKitConfig.QUICK_TILES_RULE, null) {
                error("should hit in-memory cache")
            }
            assertEquals("ResolvedSimBar", hit?.get("simBar"))
        } finally {
            DexRuntimeCache.mainThreadCheck = prevMainCheck
            DexRuntimeCache.workerOverride = prevWorker
            DexRuntimeCache.clearForTest()
        }
    }
}
