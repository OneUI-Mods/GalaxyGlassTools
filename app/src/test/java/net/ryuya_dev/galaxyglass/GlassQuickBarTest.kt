package net.ryuya_dev.galaxyglass

import net.ryuya_dev.galaxyglass.GlassQuickTiles.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassQuickBarTest {
    @Test
    fun onlyCorePlatesCanSelectComposeInsteadOfLegacy() {
        val core = setOf(Surface.CARD, Surface.GRID, Surface.SLIDER)
        assertEquals(core, Surface.entries.filter { it.coreQuick }.toSet())
        assertFalse(listOf(Surface.VOLUME_OPTIONS, Surface.VOLUME_POPUP, Surface.EDITOR).any { it.coreQuick })
    }

    @Test
    fun mediaAndDeviceBarsObserveLegacyOwnershipIndependently() {
        for (layout in listOf("qs_panel_multi_sim_preffered_slot", "qs_quick_control_bar",
            "qspanel_media_devices_bar_layout", "sec_media_view")) {
            assertTrue(layout, isQuickBarLayout(layout))
        }
        assertFalse(isQuickBarLayout("oneui_90_sec_media_view"))
        assertFalse(isQuickBarLayout("qs_panel_multi_sim_preffered_slot_popup_menu"))
        assertFalse(isQuickBarLayout("media_output_dialog"))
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
