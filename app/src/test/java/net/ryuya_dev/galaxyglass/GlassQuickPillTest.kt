package net.ryuya_dev.galaxyglass

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.TransitionDrawable
import android.widget.SeekBar
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when` as whenever

class GlassQuickPillTest {
    private fun gradient(initial: Int): GradientDrawable {
        var alpha = initial
        return mock(GradientDrawable::class.java) { call ->
            when (call.method.name) {
                "getAlpha" -> alpha
                "setAlpha" -> {
                    alpha = call.arguments[0] as Int
                    null
                }
                "mutate" -> call.mock
                else -> RETURNS_DEFAULTS.answer(call)
            }
        }
    }

    @Test
    fun brightnessKeepsTheProgressTreeAndRestoresBothTracksAcrossThemeChanges() {
        val slider = mock(SeekBar::class.java)
        val active = mock(TransitionDrawable::class.java)
        fun layers(track: Drawable) = mock(LayerDrawable::class.java).also {
            whenever(it.findDrawableByLayerId(android.R.id.background)).thenReturn(track)
            whenever(it.findDrawableByLayerId(android.R.id.progress)).thenReturn(active)
            whenever(it.getDrawable(1)).thenReturn(active)
        }
        val day = gradient(200)
        val night = gradient(150)
        val original = layers(day)
        val replacement = layers(night)
        whenever(slider.progressDrawable).thenReturn(original)
        val pill = QuickPill.BRIGHTNESS
        assertEquals(.72f, pill.reduction, 0f)
        val alpha = StockFillAlpha()
        repeat(3) { alpha.update(pill.fill(slider), 100, pill.reduction) }
        assertEquals(56, day.alpha)
        assertSame(original, slider.progressDrawable)
        assertSame(active, original.getDrawable(1))
        assertSame(active, original.findDrawableByLayerId(android.R.id.progress))
        assertFalse(alpha.changed(pill.fill(slider)))
        whenever(slider.progressDrawable).thenReturn(replacement)
        assertTrue(alpha.changed(pill.fill(slider)))
        alpha.update(pill.fill(slider), 100, pill.reduction)
        assertEquals(200, day.alpha)
        assertEquals(42, night.alpha)
        alpha.update(pill.fill(slider), 0, pill.reduction)
        assertEquals(150, night.alpha)
        verify(slider, never()).progressDrawable = any()
        verifyNoInteractions(active)
    }

    @Test
    fun unknownTracksNeverFallBackToTheProgressLayer() {
        val slider = mock(SeekBar::class.java)
        val layers = mock(LayerDrawable::class.java)
        whenever(slider.progressDrawable).thenReturn(gradient(255), layers, null)
        repeat(3) { assertNull(QuickPill.BRIGHTNESS.fill(slider)) }
        verify(layers, never()).getDrawable(1)
        verify(slider, never()).progressDrawable = any()
    }

    @Test
    fun recoilPreservesTheMaskCallbackAndNewBackgroundOnRetirement() {
        val title = mock(TextView::class.java)
        val mask = gradient(255)
        fun recoil(fill: GradientDrawable) = mock(LayerDrawable::class.java).also {
            whenever(it.numberOfLayers).thenReturn(2)
            whenever(it.getId(1)).thenReturn(android.R.id.mask)
            whenever(it.getDrawable(0)).thenReturn(fill)
            whenever(it.getDrawable(1)).thenReturn(mask)
        }
        val day = gradient(250)
        val night = gradient(200)
        val replacement = recoil(night)
        val original = recoil(day)
        whenever(title.background).thenReturn(original)
        val pill = QuickPill.BUTTON
        assertEquals(.65f, pill.reduction, 0f)
        val alpha = StockFillAlpha()
        alpha.update(pill.fill(title), 100, pill.reduction)
        assertEquals(88, day.alpha)
        whenever(title.background).thenReturn(replacement)
        assertTrue(alpha.changed(pill.fill(title)))
        alpha.update(pill.fill(title), 50, pill.reduction)
        assertEquals(250, day.alpha)
        assertEquals(135, night.alpha)
        repeat(2) { alpha.restore() }
        assertEquals(200, night.alpha)
        assertSame(replacement, title.background)
        verifyNoInteractions(mask)
        verify(title, never()).background = any()
        verify(replacement, never()).callback = any()
    }

    @Test
    fun externalAlphaWinsAndTheNextAdjustmentUsesTheNewValue() {
        val fill = gradient(255)
        val alpha = StockFillAlpha()
        val reduction = QuickPill.BUTTON.reduction
        alpha.update(fill, 60, reduction)
        fill.alpha = 100
        assertTrue(alpha.changed(fill))
        alpha.update(fill, 100, reduction)
        assertEquals(35, fill.alpha)
        alpha.restore()
        assertEquals(100, fill.alpha)
        alpha.update(fill, 60, reduction)
        fill.alpha = 87
        alpha.restore()
        assertEquals(87, fill.alpha)
    }
}
