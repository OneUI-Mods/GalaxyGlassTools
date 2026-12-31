package net.ryuya_dev.galaxyglass

import android.view.SurfaceControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassDockStreamRetryTest {
    private val state = GlassDockStreamRetryState()

    class ContainerOnly {
        fun getSurfaceControl(): SurfaceControl? = null
    }

    class InvalidControl {
        fun getRenderingSurfaceControl(): Any? = null
    }

    class RenderingControl {
        fun getRenderingSurfaceControl(): SurfaceControl? = null
    }

    @Test
    fun missingRenderingParentSelectsWallpaperBeforeAnySessionOrRetry() {
        for (type in listOf(Any::class.java, ContainerOnly::class.java, InvalidControl::class.java)) {
            assertNull(resolveRenderingSurfaceControl(type))
        }
        assertEquals(RenderingControl::class.java.getMethod("getRenderingSurfaceControl"),
            resolveRenderingSurfaceControl(RenderingControl::class.java))
    }

    @Test
    fun automaticRetriesKeepStreamSupportedUntilTheFifthFailure() {
        assertEquals(5, GlassDockStreamRetryState.MAX_FAILURES)
        assertTrue(state.supported)
        for ((index, delay) in listOf(1_000L, 2_000L, 4_000L, 8_000L).withIndex()) {
            assertEquals(delay, state.recordFailure(hostVisible = true))
            assertEquals(index + 1, state.failures)
            assertTrue(state.failed)
            assertTrue(state.retryScheduled)
            assertTrue(state.supported)

            assertTrue(state.onRetryTimer(hostVisible = true))
            assertFalse(state.retryScheduled)
            assertFalse(state.failed)
            assertTrue(state.supported)
            assertEquals(index + 1, state.failures)
        }

        assertNull(state.recordFailure(hostVisible = true))
        assertEquals(5, state.failures)
        assertFalse(state.retryScheduled)
        assertFalse(state.onRetryTimer(hostVisible = true))
        assertFalse(state.retryIfTransientFailure(hostVisible = true))
        assertTrue(state.failed)
        assertFalse(state.supported)
    }

    @Test
    fun followTransitionWallpaperChangedAndUserPresentCanInterruptBackoff() {
        // どの通知からも同じ復帰処理を経由し、描画成功までは失敗回数を引き継ぐ。
        assertFalse(state.retryIfTransientFailure(hostVisible = true))
        for (delay in listOf(1_000L, 2_000L, 4_000L, 8_000L)) {
            assertEquals(delay, state.recordFailure(hostVisible = true))
            assertTrue(state.retryIfTransientFailure(hostVisible = true))
            assertFalse(state.failed)
            assertFalse(state.retryScheduled)
            assertTrue(state.supported)
            assertFalse(state.onRetryTimer(hostVisible = true))
            assertFalse(state.retryIfTransientFailure(hostVisible = true))
        }
        assertNull(state.recordFailure(hostVisible = true))
        assertFalse(state.retryIfTransientFailure(hostVisible = true))
        assertFalse(state.supported)
    }

    @Test
    fun hiddenHostDefersRecoveryUntilVisible() {
        assertNull(state.recordFailure(hostVisible = false))
        assertFalse(state.retryScheduled)
        assertFalse(state.supported)
        assertFalse(state.retryIfTransientFailure(hostVisible = false))
        assertTrue(state.failed)
        assertTrue(state.retryIfTransientFailure(hostVisible = true))
        assertTrue(state.supported)
        assertEquals(2_000L, state.recordFailure(hostVisible = true))
    }

    @Test
    fun timerCannotStartASessionAfterHostBecomesHidden() {
        state.recordFailure(hostVisible = true)
        assertFalse(state.onRetryTimer(hostVisible = false))
        assertTrue(state.failed)
        assertFalse(state.retryScheduled)
        assertFalse(state.supported)
        assertTrue(state.retryIfTransientFailure(hostVisible = true))
    }

    @Test
    fun stopTransitionOrCloseCancelsRetryWithoutForgettingFailure() {
        state.recordFailure(hostVisible = true)
        state.cancelRetry()
        assertFalse(state.retryScheduled)
        assertFalse(state.onRetryTimer(hostVisible = true))
        assertTrue(state.failed)
        assertFalse(state.supported)
        assertEquals(1, state.failures)
        assertTrue(state.retryIfTransientFailure(hostVisible = true))
    }

    @Test
    fun firstDrawResetsFailuresAndCancelsAnyPendingRetry() {
        state.recordFailure(hostVisible = true)
        state.onRetryTimer(hostVisible = true)
        state.recordFailure(hostVisible = true)
        state.markReady()
        assertEquals(0, state.failures)
        assertFalse(state.failed)
        assertFalse(state.retryScheduled)
        assertTrue(state.supported)
        assertFalse(state.onRetryTimer(hostVisible = true))
        assertEquals(1_000L, state.recordFailure(hostVisible = true))
    }

    @Test
    fun homeActivityMatchesBothLauncherNamesOnly() {
        assertTrue(GlassHost.isHomeActivity("com.sec.android.app.launcher.Launcher"))
        assertTrue(GlassHost.isHomeActivity("com.sec.android.app.launcher.activities.LauncherActivity"))
        assertFalse(GlassHost.isHomeActivity("com.sec.android.app.launcher.activities.SettingsActivity"))
        assertFalse(GlassHost.isHomeActivity("com.example.Launcher"))
    }
}
