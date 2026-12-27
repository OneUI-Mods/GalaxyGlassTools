package net.ryuya_dev.galaxyglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassBackdropCadenceTest {
    @Test
    fun idleDelayDoublesInDisplayFramesUntilItReachesOneSecond() {
        val delaysAt120Hz = listOf(0L, 0L, 17L, 33L, 67L, 133L, 267L, 533L, 1_000L, 1_000L)
        val delaysAt60Hz = listOf(0L, 0L, 33L, 67L, 133L, 267L, 533L, 1_000L, 1_000L, 1_000L)
        val cadence = GlassBackdropCadence()
        for (index in delaysAt120Hz.indices) {
            cadence.recordIdenticalFrame()
            val frameCount = index + 1
            assertEquals(frameCount >= 3, cadence.isIdle)
            assertEquals("120 Hz・${frameCount}フレーム目", delaysAt120Hz[index], cadence.delayMillis(120f))
            assertEquals("60 Hz・${frameCount}フレーム目", delaysAt60Hz[index], cadence.delayMillis(60f))
        }
    }

    @Test
    fun invalidOrMissingRefreshRateUsesOneSecondOnlyWhenIdle() {
        val cadence = GlassBackdropCadence()
        repeat(3) { cadence.recordIdenticalFrame() }
        assertTrue(cadence.isIdle)
        assertEquals(1_000L, cadence.delayMillis(Float.NaN))
        assertEquals(1_000L, cadence.delayMillis(null))
        assertEquals(1_000L, cadence.delayMillis(Float.POSITIVE_INFINITY))
        assertEquals(1_000L, cadence.delayMillis(0f))
        assertEquals(1_000L, cadence.delayMillis(-1f))

        cadence.reset()
        assertEquals(0L, cadence.delayMillis(Float.NaN))
        assertEquals(0L, cadence.delayMillis(null))
    }

    @Test
    fun anIdleBackdropHasABoundedDelayAndResumesImmediatelyOnMovement() {
        val cadence = GlassBackdropCadence()
        repeat(20) { cadence.recordIdenticalFrame() }
        assertEquals(1_000L, cadence.delayMillis(120f))
        assertEquals(1_000L, cadence.delayMillis(60f))

        cadence.reset()
        assertFalse(cadence.isIdle)
        assertEquals(0L, cadence.delayMillis(120f))
        assertEquals(0L, cadence.delayMillis(60f))

        repeat(2) { cadence.recordIdenticalFrame() }
        assertEquals(0L, cadence.delayMillis(120f))
        cadence.recordIdenticalFrame()
        assertEquals(17L, cadence.delayMillis(120f))
    }
}
