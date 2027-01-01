package net.ryuya_dev.galaxyglass

import android.graphics.LinearGradient
import net.ryuya_dev.galaxyglass.GlassQuickTiles.SliderTrack
import net.ryuya_dev.galaxyglass.GlassQuickTiles.Surface
import net.ryuya_dev.galaxyglass.live.GlassLighting
import java.util.concurrent.FutureTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mockConstruction

class GlassQuickBarTest {
    private fun srgb(argb: Long) = argb shl 32

    @Test
    fun sliderAndCardShareBodyAndRimColorsInBothThemes() {
        val lighting = GlassLighting()
        val colors = mutableListOf<List<Int>>()
        mockConstruction(LinearGradient::class.java) { _, context ->
            colors.add((context.arguments()[4] as IntArray).toList())
        }.use {
            for (dark in listOf(false, true)) {
                colors.clear()
                for (surface in listOf(Surface.CARD, Surface.SLIDER)) {
                    lighting.gradients(360, 72, 100, dark, 50, surface.profile)
                }
                assertEquals(4, colors.size)
                assertEquals(colors[0], colors[2])
                assertEquals(colors[1], colors[3])
            }
        }
    }

    @Test
    fun circleTilesKeepFrostOnWhiteAndMaterialYouAccents() {
        val circle = Surface.CIRCLE_TILE
        assertEquals(GlassMaterial.Profile.QUICK_CONTROL, circle.profile)
        assertEquals(srgb(0xadffffff), circle.backgroundColor(srgb(0xffffffff), 100))
        assertEquals(srgb(0xad4285f4), circle.backgroundColor(srgb(0xff4285f4), 100))
        assertEquals(srgb(0xd6ffffff), circle.backgroundColor(srgb(0xffffffff), 50))
        for (color in listOf(0xa02030L, 0x20a030L, 0x2030a0L)) {
            assertEquals(srgb(0x82000000 or color), circle.backgroundColor(srgb(0xc0000000 or color), 100))
        }
    }

    @Test
    fun circleTilesFadeDarkAndTranslucentOffStatesInBothThemes() {
        val circle = Surface.CIRCLE_TILE
        assertEquals(srgb(0x47202428), circle.backgroundColor(srgb(0xff202428), 100))
        assertEquals(srgb(0x479f9f9f), circle.backgroundColor(srgb(0xff9f9f9f), 100))
        assertEquals(srgb(0x23202428), circle.backgroundColor(srgb(0x80202428), 100))
        assertEquals(srgb(0x23ffffff), circle.backgroundColor(srgb(0x80ffffff), 100))
        assertEquals(srgb(0x35ffffff), circle.backgroundColor(srgb(0xbfffffff), 100))
        assertEquals(srgb(0x51ffffff), circle.backgroundColor(srgb(0x80ffffff), 50))
        assertEquals(srgb(0xffffffff), circle.backgroundColor(srgb(0xffffffff), 0))
        val wideColor = srgb(0xff202428) or 1L
        assertEquals(wideColor, circle.backgroundColor(wideColor, 100))
    }

    @Test
    fun lightVolumeIconUsesTheExtendedScaleOnlyForMedia() {
        for (volume in listOf(0, 1, 10, 19)) {
            assertTrue(shouldUseLightVolumeIcon(3, volume, dark = true, sliderStrength = 1))
        }
        for (volume in listOf(20, 150)) {
            assertFalse(shouldUseLightVolumeIcon(3, volume, dark = true, sliderStrength = 100))
        }
        for (stream in listOf(0, 11)) {
            assertTrue(shouldUseLightVolumeIcon(stream, -1, dark = true, sliderStrength = 100))
            assertTrue(shouldUseLightVolumeIcon(stream, 0, dark = true, sliderStrength = 100))
            assertFalse(shouldUseLightVolumeIcon(stream, 1, dark = true, sliderStrength = 100))
            assertFalse(shouldUseLightVolumeIcon(stream, 7, dark = true, sliderStrength = 100))
        }
    }

    @Test
    fun lightThemeOrDisabledSliderKeepsStockVolumeIcon() {
        for ((stream, volume) in listOf(3 to 0, 3 to 19, 0 to 0)) {
            assertFalse(shouldUseLightVolumeIcon(stream, volume, dark = false, sliderStrength = 100))
            assertFalse(shouldUseLightVolumeIcon(stream, volume, dark = true, sliderStrength = 0))
            assertFalse(shouldUseLightVolumeIcon(stream, volume, dark = true, sliderStrength = -1))
        }
    }

    @Test
    fun sliderLayersScaleTogetherButOnlyTheExactTrackRectangleChanges() {
        val stock = srgb(0x26ffffff)
        var level = 100
        val track = SliderTrack { level }
        val source = Any()
        track.bind(source, true)
        assertEquals(stock, track.rectColor(stock))
        track.draw(source) {
            assertEquals(srgb(0x05ffffff), Surface.SLIDER.backgroundColor(stock, level))
            assertEquals(Surface.SLIDER.backgroundColor(stock, level), track.rectColor(stock))
            for (other in listOf(srgb(0xffffffff), srgb(0x27ffffff), srgb(0x26fffffe), stock or 1L, 0L)) {
                assertEquals(other, track.rectColor(other))
            }
            level = 50
            assertEquals(srgb(0x15ffffff), track.rectColor(stock))
            level = 0
            assertEquals(stock, track.rectColor(stock))
        }
        assertEquals(0L, Surface.SLIDER.backgroundColor(0L, 100))
    }

    @Test
    fun combinedBarsNeverInheritTheStandaloneTrackTint() {
        val stock = srgb(0x26ffffff)
        val track = SliderTrack { 100 }
        val standalone = listOf(1)
        val combined = listOf(1)
        track.bind(standalone, true)
        track.bind(combined, false)
        track.draw(standalone) {
            assertEquals(srgb(0x05ffffff), track.rectColor(stock))
            track.draw(combined) { assertEquals(stock, track.rectColor(stock)) }
            assertEquals(srgb(0x05ffffff), track.rectColor(stock))
        }
        track.bind(standalone, false)
        track.draw(standalone) { assertEquals(stock, track.rectColor(stock)) }
        track.draw(null) { assertEquals(stock, track.rectColor(stock)) }
    }

    @Test
    fun sliderTrackScopeSurvivesNestingAndIsClearedAfterFailure() {
        val stock = srgb(0x26ffffff)
        val track = SliderTrack { 100 }
        val source = Any()
        track.bind(source, true)
        assertThrows(IllegalStateException::class.java) {
            track.draw(source) {
                track.draw(source) { assertEquals(srgb(0x05ffffff), track.rectColor(stock)) }
                assertEquals(srgb(0x05ffffff), track.rectColor(stock))
                val otherThread = FutureTask { track.rectColor(stock) }
                Thread(otherThread).start()
                assertEquals(stock, otherThread.get())
                error("描画中断")
            }
        }
        assertEquals(stock, track.rectColor(stock))
    }

    @Test
    fun onlyCorePlatesCanSelectComposeInsteadOfLegacy() {
        val core = setOf(Surface.CARD, Surface.GRID, Surface.SLIDER)
        assertEquals(core, Surface.entries.filter { it.coreQuick }.toSet())
        assertFalse(listOf(Surface.VOLUME_OPTIONS, Surface.VOLUME_POPUP, Surface.EDITOR).any { it.coreQuick })
    }

    @Test
    fun mediaAndDeviceBarsObserveLegacyOwnershipIndependently() {
        for (layout in listOf("qs_panel_multi_sim_preffered_slot", "qs_quick_control_bar",
            "qspanel_media_devices_bar_layout", "sec_quick_settings_brightness_dialog", "sec_media_view")) {
            assertTrue(layout, isQuickBarLayout(layout))
        }
        assertFalse(isQuickBarLayout("oneui_90_sec_media_view"))
        assertFalse(isQuickBarLayout("qs_panel_multi_sim_preffered_slot_popup_menu"))
        assertFalse(isQuickBarLayout("media_output_dialog"))
    }

    @Test
    fun existingShadeAndInflationUseTheSamePillRootsAndChildren() {
        val brightness = "sec_quick_settings_brightness_dialog"
        val buttons = "qspanel_media_devices_bar_layout"
        val roots = GlassSystemSurfaces.EXISTING_PANEL_PLATES
        assertEquals("brightness_slider", roots[brightness])
        assertEquals("media_device_bar", roots[buttons])
        val layouts = mapOf(brightness to 1, buttons to 2)
        val ids = mapOf("slider_container" to 3, "quickcontrol_title" to 4, "media_title" to 5,
            "device_touch_area" to 6, "media_touch_area" to 7)
        val resolved = GlassSystemCatalog.resolve { name, type, _ ->
            (if (type == "layout") layouts else ids)[name] ?: 0
        }
        assertTrue(resolved.getValue(1).dialog)
        assertEquals(listOf(GlassSystemCatalog.Target(3, 24, shadeBackdrop = true)), resolved.getValue(1).targets)
        assertEquals(listOf(4, 5).map { GlassSystemCatalog.Target(it, 24, shadeBackdrop = true) },
            resolved.getValue(2).targets)
        assertEquals(QuickPill.BUTTON, shadePill(buttons, true, false, false))
    }

    @Test
    fun brightnessDialogAndShadeNeverShareAPill() {
        val layout = GlassSystemCatalog.BRIGHTNESS
        assertEquals(QuickPill.BRIGHTNESS, shadePill(layout, true, false, false))
        assertNull(shadePill(layout, false, false, false))
        assertNull(shadePill(layout, true, true, false))
        assertNull(shadePill(layout, true, false, true))
        val dialog = GlassSystemCatalog.resolve { name, _, _ -> if (name == layout) 1 else 0 }.getValue(1)
        assertTrue(dialog.dialog)
        assertTrue(dialog.targets.isEmpty())
    }

    private fun catalog(buttonGroupId: Int) = GlassSystemCatalog.resolve { name, type, packageName ->
        assertEquals("com.android.systemui", packageName)
        when {
            type == "layout" && name == "qs_panel_multi_sim_preffered_slot" -> 1
            type == "layout" && name == "qs_quick_control_bar" -> 2
            type == "id" && name == "slot_button_group" -> buttonGroupId
            else -> 0
        }
    }

    @Test
    fun simPlateFollowsTheAnimatedGroupWhileQuickControlStaysOnItsRoot() {
        val surfaces = catalog(buttonGroupId = 42)
        assertEquals(GlassSystemCatalog.Target(42, 29, shadeBackdrop = true), surfaces.getValue(1).targets.single())
        assertEquals(GlassSystemCatalog.Target(0, 24, shadeBackdrop = true), surfaces.getValue(2).targets.single())
    }

    @Test
    fun missingButtonGroupNeverFallsBackToTheSimRoot() {
        assertFalse(catalog(buttonGroupId = 0).containsKey(1))
    }

    @Test
    fun onlyAnEnabledLiveQuickPlateOwnsTheBackground() {
        assertTrue(isLegacyQuickActive(retired = false, level = 1))
        assertFalse(isLegacyQuickActive(retired = false, level = 0))
        assertFalse(isLegacyQuickActive(retired = false, level = -1))
        assertFalse(isLegacyQuickActive(retired = true, level = 100))
    }

    @Test
    fun wrappingAndRestoringAVisibleBarEachRequireOneRefresh() {
        assertTrue(needsSurfaceRefresh(visible = true, legacyOwnsBackground = true, hasEffect = true))
        assertFalse(needsSurfaceRefresh(visible = true, legacyOwnsBackground = true, hasEffect = false))
        assertTrue(needsSurfaceRefresh(visible = true, legacyOwnsBackground = false, hasEffect = false))
        assertFalse(needsSurfaceRefresh(visible = true, legacyOwnsBackground = false, hasEffect = true))
    }

    @Test
    fun hiddenBarReleasesItsEffectWithoutReapplyingIt() {
        assertTrue(needsSurfaceRefresh(visible = false, legacyOwnsBackground = false, hasEffect = true))
        assertFalse(needsSurfaceRefresh(visible = false, legacyOwnsBackground = false, hasEffect = false))
    }
}
