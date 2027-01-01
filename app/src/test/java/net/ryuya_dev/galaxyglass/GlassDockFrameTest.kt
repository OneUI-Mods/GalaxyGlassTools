package net.ryuya_dev.galaxyglass

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Trace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when` as whenever

class GlassDockFrameTest {
    @Test
    fun onlyVisibleConnectedOutputPresentsFramesAndStyleChanges() {
        val token = Any()
        for (newFrame in listOf(true, false)) {
            fun action(hasOutput: Boolean, outputToken: Any?, visible: Boolean) =
                dockFrameAction(newFrame, hasOutput, outputToken, visible)

            val unavailable = if (newFrame) DockFrameAction.DRAIN_ONLY else DockFrameAction.SKIP
            assertEquals(DockFrameAction.PRESENT, action(true, token, true))
            assertEquals(unavailable, action(true, token, false))
            assertEquals(unavailable, action(true, null, true))
            assertEquals(unavailable, action(true, null, false))
            assertEquals(unavailable, action(false, token, true))
            assertEquals(unavailable, action(false, token, false))
            assertEquals(unavailable, action(false, null, true))
            assertEquals(unavailable, action(false, null, false))
        }
    }

    // 実際の EGL 初期化を省き、直前の壁紙が残っている状態を再現する。
    private fun field(name: String) = GlassDockRenderer::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun rendererWithFrame(source: SurfaceTexture) = GlassDockRenderer().also {
        field("input").set(it, source)
        field("hasFrame").setBoolean(it, true)
        field("lastTimestamp").setLong(it, 42L)
    }

    private fun assertWaitingForFrame(renderer: GlassDockRenderer) {
        assertFalse(field("hasFrame").getBoolean(renderer))
        assertEquals(Long.MIN_VALUE, field("lastTimestamp").getLong(renderer))
        field("target").set(renderer, mock(EGLSurface::class.java))
        assertFalse(renderer.draw(mock(GlassDockRenderer.Shape::class.java), newFrame = false))
    }

    @Test
    fun hidingWithoutANewFrameInvalidatesTheLastWallpaper() {
        val source = mock(SurfaceTexture::class.java)
        val renderer = rendererWithFrame(source)
        renderer.invalidateFrame()
        assertWaitingForFrame(renderer)
        verifyNoInteractions(source)
    }

    @Test
    fun hiddenOutputConsumesEveryNotificationWithoutUsingItsContents() {
        val source = mock(SurfaceTexture::class.java)
        val renderer = rendererWithFrame(source)
        field("target").set(renderer, mock(EGLSurface::class.java))
        repeat(2) { renderer.drainFrame() }
        assertWaitingForFrame(renderer)
        verify(source, times(2)).updateTexImage()
        verifyNoMoreInteractions(source)
    }

    @Test
    fun drawingWhileDetachedStillDrainsTheInput() {
        val source = mock(SurfaceTexture::class.java)
        val renderer = rendererWithFrame(source)
        assertFalse(renderer.draw(mock(GlassDockRenderer.Shape::class.java), newFrame = true))
        assertWaitingForFrame(renderer)
        verify(source).updateTexImage()
        verifyNoMoreInteractions(source)
    }

    @Test
    fun duplicateTimestampsAreSuppressedOnlyUntilTheFrameIsInvalidated() {
        val source = mock(SurfaceTexture::class.java)
        whenever(source.timestamp).thenReturn(42L)
        val renderer = GlassDockRenderer()
        val output = mock(EGLSurface::class.java)
        field("input").set(renderer, source)
        field("target").set(renderer, output)
        val shape = GlassDockRenderer.Shape(80, 20, 0f, 0f, 1f, 1f, 80, 20, 10f, 1f, 1f, false)
        mockStatic(Trace::class.java).use {
            mockStatic(GLES20::class.java).use {
                mockStatic(EGL14::class.java).use { egl ->
                    egl.`when`<Boolean> { EGL14.eglSwapBuffers(EGL14.EGL_NO_DISPLAY, output) }.thenReturn(true)
                    assertFalse(renderer.draw(shape, newFrame = false))
                    assertTrue(renderer.draw(shape, newFrame = true))
                    assertFalse(renderer.draw(shape, newFrame = true))
                    renderer.drainFrame()
                    val updated = shape.copy(opacity = 0.5f)
                    assertFalse(renderer.draw(updated, newFrame = false))
                    assertTrue(renderer.draw(updated, newFrame = true))
                    egl.verify({ EGL14.eglSwapBuffers(EGL14.EGL_NO_DISPLAY, output) }, times(2))
                }
            }
        }
        verify(source, times(4)).updateTexImage()
    }
}
