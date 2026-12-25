package net.ryuya_dev.galaxyglass

import net.ryuya_dev.galaxyglass.GlassDockWallpaperTransform.IDENTITY
import net.ryuya_dev.galaxyglass.GlassDockWallpaperTransform.computeWallpaperTransform
import net.ryuya_dev.galaxyglass.GlassDockWallpaperTransform.mapDockSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassDockWallpaperTransformTest {
    private var nowMs = 0L
    private val state = GlassDockWallpaperState { nowMs }

    @Test
    fun pausedZoomKeepsItsScaleWithoutRequestingMoreFrames() {
        state.onScale(1.15f)
        assertTrue(state.animating)
        state.onPause()
        state.onScale(1.15f)
        assertEquals(1.15f, state.scale, 0f)
        assertFalse(state.animating)
        state.onResume()
        assertTrue(state.animating)
        state.onSurfaceDestroyed()
        assertFalse(state.animating)
    }

    @Test
    fun rightMarginPreservesFullDockWidthInsideHotseatPadding() {
        val rightMargin = dockTrailingMargin(hostSize = 1440, trailingPadding = 52, outputEnd = 1404)
        assertEquals(-16, rightMargin)
        assertEquals(1368, 1440 - 52 - rightMargin - 36)
    }

    @Test
    fun bottomMarginPreservesDockHeightAcrossPaddingChanges() {
        for (paddingBottom in listOf(0, 36, 52)) {
            val bottomMargin = dockTrailingMargin(hostSize = 354, trailingPadding = paddingBottom, outputEnd = 318)
            assertEquals(282, 354 - paddingBottom - bottomMargin - 36)
        }
    }

    @Test
    fun pauseKeepsZoomEvenIfAnOldTimeoutFires() {
        state.onScale(1.4f)
        state.onPause()
        assertTrue(state.paused)
        assertNull(state.timeoutAtMs)

        nowMs = 3_000L
        state.onTimeout()
        assertEquals(1.4f, state.scale, 0f)
        assertTrue(state.paused)
        state.onScale(1.35f)
        assertEquals(1.35f, state.scale, 0f)
        assertNull(state.timeoutAtMs)
    }

    @Test
    fun resumeStartsANewTimeoutFromResumeTime() {
        state.onScale(1.4f)
        state.onPause()
        nowMs = 1_086L
        state.onResume()
        assertFalse(state.paused)
        assertEquals(1.4f, state.scale, 0f)
        assertEquals(3_586L, state.timeoutAtMs)

        nowMs = 3_586L
        state.onTimeout()
        assertEquals(1f, state.scale, 0f)
        assertNull(state.timeoutAtMs)
    }

    @Test
    fun surfaceDestructionClearsPauseAndZoom() {
        state.onScale(1.4f)
        state.onPause()
        state.onSurfaceDestroyed()
        assertFalse(state.paused)
        assertEquals(1f, state.scale, 0f)
        state.onResume()
        assertNull(state.timeoutAtMs)
    }

    @Test
    fun onlyClosingEndResetsTheZoom() {
        state.onScale(1.21f)
        nowMs = 100L
        state.onEnd(isOpen = true)
        assertEquals(1.21f, state.scale, 0f)
        assertEquals(2_500L, state.timeoutAtMs)

        state.onPause()
        state.onEnd(isOpen = false)
        assertEquals(1f, state.scale, 0f)
        assertFalse(state.paused)
        assertNull(state.timeoutAtMs)
    }

    @Test
    fun everyScaleUpdateExtendsTheTimeoutUntilUnity() {
        state.onScale(1.4f)
        assertEquals(2_500L, state.timeoutAtMs)
        nowMs = 500L
        state.onScale(1.4f)
        assertEquals(3_000L, state.timeoutAtMs)
        nowMs = 600L
        state.onScale(1.1f)
        assertEquals(3_100L, state.timeoutAtMs)
        state.onScale(1f)
        assertEquals(1f, state.scale, 0f)
        assertNull(state.timeoutAtMs)
    }

    @Test
    fun normalizedUnityAlsoReleasesPause() {
        state.onScale(1.1f)
        state.onPause()
        state.onScale(1.0001f)
        assertFalse(state.paused)
        assertEquals(1f, state.scale, 0f)
        assertNull(state.timeoutAtMs)
    }

    @Test
    fun invalidScaleOrDimensionsReturnIdentity() {
        for (scale in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -1f, 0f, -0f)) {
            assertSame(IDENTITY, computeWallpaperTransform(scale, 1080, 2400))
        }
        for (size in listOf(0, -1, Int.MIN_VALUE)) {
            assertSame(IDENTITY, computeWallpaperTransform(1.15f, size, 2400))
            assertSame(IDENTITY, computeWallpaperTransform(1.15f, 1080, size))
        }
    }

    @Test
    fun toleranceUsesTheRepresentableDistanceFromUnity() {
        for (scale in listOf(1f, 0.99951f, 1.0005f)) {
            assertSame(IDENTITY, computeWallpaperTransform(scale, 1, 1))
        }
        for (scale in listOf(Math.nextUp(1.0005f), 0.99949f)) {
            assertEquals(scale, computeWallpaperTransform(scale, 1, 1).scale, 0f)
        }
    }

    @Test
    fun identityPreservesOriginalSampleBitsIncludingFractionalBounds() {
        val left = 73.3125f
        val top = 2134.8125f
        val sample = mapDockSample(left, top, 931f, 221f, 892.25f, 203.125f, 27, 1600, BackdropTransform())
        assertEquals((left - 27).toRawBits(), sample.leftInSource.toRawBits())
        assertEquals((top - 1600).toRawBits(), sample.topInSource.toRawBits())
        assertEquals((892.25f / 931f).toRawBits(), sample.screenScaleX.toRawBits())
        assertEquals((203.125f / 221f).toRawBits(), sample.screenScaleY.toRawBits())
    }

    @Test
    fun sameZoomUsesCurrentScreenCenterAfterRotation() {
        val scale = 1.125f
        val landscape = computeWallpaperTransform(scale, 3120, 1440)
        val portrait = computeWallpaperTransform(scale, 1440, 3120)
        assertEquals(BackdropTransform(scale, -195f, -90f), landscape)
        assertEquals(BackdropTransform(scale, -90f, -195f), portrait)
        val sample = mapDockSample(720f, 1560f, 100f, 100f, 100f, 100f, 0, 0, portrait)
        assertEquals(720f, sample.leftInSource, 0f)
        assertEquals(1560f, sample.topInSource, 0f)
    }

    @Test
    fun zoomMovesBottomLeftSampleTowardsCenterBeforeCropping() {
        val zoom = computeWallpaperTransform(1.15f, 1080, 2400)
        assertEquals(-81f, zoom.translateX, 0.0001f)
        assertEquals(-180f, zoom.translateY, 0.0001f)
        val sample = mapDockSample(54f, 2100f, 972f, 200f, 972f, 200f, 12, 1600, zoom)
        assertTrue(sample.leftInSource > 54f - 12)
        assertTrue(sample.topInSource < 2100f - 1600)
        assertEquals(105.391304f, sample.leftInSource, 0.0001f)
        assertEquals(382.608696f, sample.topInSource, 0.0002f)
        assertEquals(1f / 1.15f, sample.screenScaleX, 0f)
        assertEquals(1f / 1.15f, sample.screenScaleY, 0f)
    }

    @Test
    fun scaledDockAndWallpaperMapBackToPhysicalScreenOnBothAxes() {
        val zoom = computeWallpaperTransform(1.125f, 1441, 3121)
        val sample = mapDockSample(186f, 2574f, 1200f, 320f, 1050f, 240f, 80, 2080, zoom)
        assertEquals(0.875f / 1.125f, sample.screenScaleX, 0f)
        assertEquals(0.75f / 1.125f, sample.screenScaleY, 0f)
        for (fraction in listOf(0f, 0.5f, 1f)) {
            val x = sample.leftInSource + 80 + 1200 * fraction * sample.screenScaleX
            val y = sample.topInSource + 2080 + 320 * fraction * sample.screenScaleY
            assertEquals(186f + 1050 * fraction, (x - 720.5f) * 1.125f + 720.5f, 0.0003f)
            assertEquals(2574f + 240 * fraction, (y - 1560.5f) * 1.125f + 1560.5f, 0.0003f)
        }
    }

    @Test
    fun zoomOutKeepsHalfPixelPivotAndLeavesClampingToShader() {
        val zoom = computeWallpaperTransform(0.5f, 101, 201)
        assertEquals(BackdropTransform(0.5f, 25.25f, 50.25f), zoom)
        val sample = mapDockSample(0f, 0f, 100f, 200f, 100f, 200f, 0, 0, zoom)
        assertEquals(DockSample(-50.5f, -100.5f, 2f, 2f), sample)
    }
}
