package net.ryuya_dev.galaxyglass

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassSystemSurfaceEffectTest {
    @Test
    fun singleRadiusTracksExpansionAndCollapseWithoutAUsableOutline() {
        val radii = FloatArray(8)
        for (radius in listOf(72f, 18.5f, 72f)) {
            assertTrue(resolveGradientRadii(null, radius, radii))
            assertArrayEquals(FloatArray(8) { radius }, radii, 0f)
        }
    }

    @Test
    fun explicitCornersTakePriorityOverASingleRadius() {
        val corners = floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 0f, 0f)
        val radii = FloatArray(8)
        assertTrue(resolveGradientRadii(corners, 28f, radii))
        assertArrayEquals(corners, radii, 0f)
        assertTrue(resolveGradientRadii(floatArrayOf(2f), 14f, radii))
        assertArrayEquals(FloatArray(8) { 14f }, radii, 0f)
    }

    @Test
    fun missingCornersAndNonPositiveRadiusLeaveTheViewFallbackAvailable() {
        val radii = FloatArray(8)
        for (radius in listOf(0f, -1f, Float.NaN)) {
            assertFalse(resolveGradientRadii(null, radius, radii))
        }
    }
}
