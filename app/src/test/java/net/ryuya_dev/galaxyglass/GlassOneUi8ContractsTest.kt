package net.ryuya_dev.galaxyglass

import android.graphics.Bitmap
import android.graphics.Rect
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("UNUSED_PARAMETER")
class GlassOneUi8ContractsTest {
    open class ModernRow {
        @JvmField var mOnKeyguard = true
    }

    class ModernNotification : ModernRow()

    open class LegacyRow

    class LegacyNotification : LegacyRow() {
        @JvmField var mOnKeyguard = true
    }

    class Shelf : LegacyRow()

    @Test
    fun keyguardPrefersBaseFieldWhenBothTypesExposeIt() {
        val field = resolveOnKeyguardField(ModernRow::class.java, LegacyNotification::class.java)
        assertEquals(ModernRow::class.java, field.declaringClass)
        val notification = ModernNotification()
        assertTrue(isOnKeyguard(field, notification))
        notification.mOnKeyguard = false
        assertFalse(isOnKeyguard(field, notification))
    }

    @Test
    fun legacyKeyguardSkipsShelfAndMissingParent() {
        val field = resolveOnKeyguardField(LegacyRow::class.java, LegacyNotification::class.java)
        assertEquals(LegacyNotification::class.java, field.declaringClass)
        assertTrue(isOnKeyguard(field, LegacyNotification()))
        assertFalse(isOnKeyguard(field, LegacyRow()))
        assertFalse(isOnKeyguard(field, Shelf()))
        assertFalse(isOnKeyguard(field, null))
    }

    @Test
    fun absentKeyguardFieldRejectsContract() {
        assertThrows(NoSuchFieldException::class.java) {
            resolveOnKeyguardField(LegacyRow::class.java, Shelf::class.java)
        }
    }

    class ModernMorph {
        @JvmField var mIsScreenOn = false
    }

    @Test
    fun briefPopupPreservesNativeScreenStateWhenAvailable() {
        val morph = ModernMorph()
        val field = requireNotNull(resolveScreenOnField(morph.javaClass))
        assertFalse(field.getBoolean(morph))
        morph.mIsScreenOn = true
        assertTrue(field.getBoolean(morph))
    }

    @Test
    fun briefPopupAcceptsMissingScreenState() {
        assertNull(resolveScreenOnField(Any::class.java))
    }

    class LegacyBlur {
        fun crop(mode: Int, bitmap: Bitmap, bounds: Rect) {}
    }

    class BothBlurMethods {
        fun current(bounds: Rect, bitmap: Bitmap) {}
        fun legacy(mode: Int, bitmap: Bitmap, bounds: Rect) {}
    }

    class InvalidBlur {
        fun wrongOrder(bitmap: Bitmap, bounds: Rect) {}
        fun wrongReturn(bounds: Rect, bitmap: Bitmap) = true
    }

    class AmbiguousBlur {
        fun first(bounds: Rect, bitmap: Bitmap) {}
        fun second(bounds: Rect, bitmap: Bitmap) {}
    }

    @Test
    fun folderPrefersTwoArgumentCrop() {
        assertEquals("current", findBlurCropMethod(BothBlurMethods::class.java)?.name)
    }

    @Test
    fun folderAcceptsLegacyThreeArgumentCrop() {
        assertEquals("crop", findBlurCropMethod(LegacyBlur::class.java)?.name)
    }

    @Test
    fun folderSkipsMissingIncompatibleOrAmbiguousCrop() {
        assertNull(findBlurCropMethod(Any::class.java))
        assertNull(findBlurCropMethod(InvalidBlur::class.java))
        assertNull(findBlurCropMethod(AmbiguousBlur::class.java))
    }

    @Test
    fun quickProfilesFollowViewClass() {
        assertEquals(GlassMaterial.Profile.QUICK_CONTROL, resolveLegacyQuickProfile("com.android.systemui.qs.LargeTileView"))
        assertEquals(GlassMaterial.Profile.QUICK_SLIDER, resolveLegacyQuickProfile("BrightnessBar"))
        assertEquals(GlassMaterial.Profile.QUICK_SLIDER, resolveLegacyQuickProfile("SecVolumeView"))
        assertEquals(GlassMaterial.Profile.QUICK_GROUP, resolveLegacyQuickProfile("TileChunkLayoutBar"))
    }

    @Test
    fun quickRadiusUsesOutlineOrFallbackAndClampsToShorterSide() {
        assertEquals(9f, resolveLegacyQuickRadius(9f, 26f, 80, 60), 0f)
        assertEquals(26f, resolveLegacyQuickRadius(Float.NaN, 26f, 80, 60), 0f)
        assertEquals(16f, resolveLegacyQuickRadius(0f, 26f, 32, 60), 0f)
        assertEquals(12f, resolveLegacyQuickRadius(80f, 26f, 60, 24), 0f)
        assertEquals(0f, resolveLegacyQuickRadius(9f, 26f, 60, 0), 0f)
    }

    open class IncompleteHelper {
        fun addBarBackground(view: View, noRipple: Boolean) {}
        fun setBackGroundDrawable(view: View, color: Int) {}
        fun removeFromBarBackground(view: View, extra: Boolean) {}
    }

    class ColoredBackgroundHelper : IncompleteHelper() {
        fun removeFromBarBackground(view: View) {}
    }

    @Test
    fun quickMethodsResolveExactPublicSignatures() {
        val type = ColoredBackgroundHelper::class.java
        val methods = LegacyQuickMethods(type)
        assertEquals(type.getMethod("addBarBackground", View::class.java, java.lang.Boolean.TYPE), methods.add)
        assertEquals(type.getMethod("setBackGroundDrawable", View::class.java, Integer.TYPE), methods.update)
        assertEquals(type.getMethod("removeFromBarBackground", View::class.java), methods.remove)
    }

    @Test
    fun quickMethodsIgnoreMissingOrOverloadedRemoval() {
        val methods = LegacyQuickMethods(IncompleteHelper::class.java)
        assertEquals("addBarBackground", methods.add.name)
        assertEquals("setBackGroundDrawable", methods.update.name)
        assertNull(methods.remove)
    }

    class AlternateHelper {
        fun addToBarBackground(view: View, noRipple: Boolean) {}
        fun setBackGroundDrawable(view: View, color: Int) {}
    }

    class MissingUpdate {
        fun addBarBackground(view: View, noRipple: Boolean) {}
    }

    @Test
    fun quickMethodsAcceptAlternateAddButRequireBothWriters() {
        assertEquals("addToBarBackground", LegacyQuickMethods(AlternateHelper::class.java).add.name)
        assertThrows(NoSuchMethodException::class.java) { LegacyQuickMethods(MissingUpdate::class.java) }
        assertThrows(NoSuchMethodException::class.java) { LegacyQuickMethods(Any::class.java) }
    }
}
