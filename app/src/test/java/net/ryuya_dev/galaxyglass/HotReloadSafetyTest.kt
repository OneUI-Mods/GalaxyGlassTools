package net.ryuya_dev.galaxyglass

import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.error.HookFailedError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class HotReloadSafetyTest {
    private fun hook(onUnhook: () -> Unit): HookHandle =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(HookHandle::class.java)) { _, method, _ ->
            check(method.name == "unhook")
            onUnhook()
            null
        } as HookHandle

    @Test
    fun delayedStartupRollsBackOnlyLiveHandlesInReverseOrder() {
        val releases = mutableListOf<Int>()
        val method = String::class.java.getMethod("length")
        fun record(id: Int) = ModernHook.recordHook(method, hook { releases += id })
        ModernHook.beginStartup()
        val first = record(1)
        record(2).unhook()
        record(3)
        ModernHook.protectStartup({ ModernHook.finishStartup(success = false) }) {
            throw HookFailedError("遅延初期化に失敗")
        }
        first.unhook()
        assertEquals(listOf(2, 3, 1), releases)
        ModernHook.beginStartup()
        val live = record(4)
        ModernHook.finishStartup(success = true)
        ModernHook.finishStartup(success = false)
        assertEquals(listOf(2, 3, 1), releases)
        live.unhook()
        assertEquals(listOf(2, 3, 1, 4), releases)
    }

    @Test
    fun executorIsIdleOnlyWhenNoTaskIsRunningOrQueued() {
        val worker = BackgroundExecutors.serial("HotReloadSafetyTest", daemon = true)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        try {
            assertTrue(GlassHost.isExecutorIdle(worker))

            // スレッドの起動前にキューだけを埋め、実行数がゼロでも退避できないことを確認する。
            worker.queue.add(Runnable {
                started.countDown()
                release.await()
            })
            assertEquals(0, worker.activeCount)
            assertFalse(GlassHost.isExecutorIdle(worker))

            assertTrue(worker.prestartCoreThread())
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertTrue(worker.queue.isEmpty())
            assertFalse(GlassHost.isExecutorIdle(worker))
            worker.execute { completed.countDown() }
            assertFalse(GlassHost.isExecutorIdle(worker))

            release.countDown()
            worker.shutdown()
            // 完了通知の直後は実行数がまだ更新されていないため、スレッドの終了まで待つ。
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            assertEquals(0L, completed.count)
            assertTrue(GlassHost.isExecutorIdle(worker))
        } finally {
            release.countDown()
            worker.shutdownNow()
        }
    }

    @Test
    fun reloadDuringDiscoveryAndLateCallbackReleaseOldHooksOnlyOnce() {
        val pending = PendingOldHooks()
        var releases = 0
        pending.track(listOf(hook { releases++ }))
        assertEquals(1, pending.pendingCount)
        assertEquals(0, releases)
        assertEquals(1, pending.unhookAll())
        assertEquals(0, pending.pendingCount)
        assertEquals(0, pending.unhookAll())
        assertEquals(1, releases)
    }

    @Test
    fun failedInstallationReleasesOldHooksAndPreservesTheFailure() {
        val pending = PendingOldHooks()
        var releases = 0
        pending.track(listOf(hook { releases++ }))
        val failure = LinkageError("フック登録失敗")
        val thrown = assertThrows(LinkageError::class.java) {
            pending.unhookAfter { throw failure }
        }
        assertSame(failure, thrown)
        assertEquals(1, releases)
        assertEquals(0, pending.pendingCount)
        assertEquals(0, pending.unhookAll())
    }

    @Test
    fun unhookFailureDoesNotSkipRemainingHandlesOrRetryTheFailedHandle() {
        val errors = mutableListOf<Throwable>()
        val pending = PendingOldHooks { errors.add(it) }
        val failure = IllegalStateException("フック解除失敗")
        var attempts = 0
        var released = 0
        pending.track(listOf(
            hook {
                attempts++
                throw failure
            },
            hook { released++ },
            hook { released++ },
        ))
        assertEquals(3, pending.unhookAll())
        assertEquals(0, pending.unhookAll())
        assertEquals(1, attempts)
        assertEquals(2, released)
        assertSame(failure, errors.single())
    }

    @Test
    fun runningHookRefusesRetirementAndRetiredGateBypassesHook() {
        val gate = HotReloadGate()
        gate.track()
        val retired = gate.runOrBypass({ error("退避前です") }) {
            gate.tryRetire { error("フック実行中の保存です") }
        }
        assertFalse(retired)
        assertFalse(gate.isRetired)
        assertTrue(gate.tryRetire {})
        assertTrue(gate.isRetired)
        assertEquals("stock", gate.runOrBypass({ "stock" }) { error("退避済みです") })
    }

    @Test
    fun failedSaveKeepsGateActiveAndDefersCleanupUntilRetry() {
        val gate = HotReloadGate()
        gate.track()
        var cleanups = 0
        gate.addRetireAction { cleanups++ }
        assertThrows(IllegalStateException::class.java) {
            gate.tryRetire { error("退避失敗") }
        }
        assertFalse(gate.isRetired)
        assertEquals(0, cleanups)
        assertEquals("active", gate.runOrBypass({ "stock" }) { "active" })
        assertTrue(gate.tryRetire {})
        assertEquals(1, cleanups)
    }
}
