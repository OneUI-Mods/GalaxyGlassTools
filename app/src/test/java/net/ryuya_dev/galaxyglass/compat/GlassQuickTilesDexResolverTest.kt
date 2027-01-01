package net.ryuya_dev.galaxyglass.compat

import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.DndActions
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.bindings
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.findDndActions
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.headerActionIcon
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.isHeaderTooltip
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.isStandaloneRoundTile
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.isStandaloneSlider
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.matchesRoundIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassQuickTilesDexResolverTest {
    private val classId = "\$r8\$classId"
    private val details = "com.android.systemui.samsung.quicksetting.ui.details."
    private val tiles = "com.android.systemui.samsung.quicksetting.ui.tiles."

    @Test
    fun standaloneSlidersRequireBothTheProgressAndActionOwners() {
        val progress = tiles + "IconProgressBarKt\$\$ExternalSyntheticLambda9"
        for (bar in listOf("BrightBar", "VolumeBar")) {
            val action = tiles + bar + "Kt\$\$ExternalSyntheticLambda5"
            assertTrue(isStandaloneSlider(progress, action))
            assertTrue(isStandaloneSlider(progress, action.replace("5", "17")))
            assertFalse(isStandaloneSlider(progress.replace("ProgressBar", "ProgressBarWithTile"), action))
            assertFalse(isStandaloneSlider(progress, action.replace("BarKt", "BarWithTileKt")))
            assertFalse(isStandaloneSlider(null, action))
        }
        assertFalse(isStandaloneSlider(progress, tiles + "OtherBarKt\$1"))
        assertFalse(isStandaloneSlider(progress, null))
    }

    @Test
    fun roundTileRequiresTheQuickTileBackgroundAndOneCell() {
        val background = tiles + "QuickTileKt\$QuickTile\$8\$1\$6\$1\$7\$1"
        assertTrue(isStandaloneRoundTile(background, true))
        assertFalse(isStandaloneRoundTile(background, false))
        for (owner in listOf("QuickTileBoxItemLayoutKt", "CompanionQuickTileKt", "TopBannerButtonKt", "QuickTileKtOther")) {
            assertFalse(isStandaloneRoundTile(tiles + owner + "\$1", true))
        }
        assertFalse(isStandaloneRoundTile(null, true))
    }

    @Test
    fun roundIconRequiresTheOneUiNineParameterLayout() {
        val modifier = Any::class.java
        val parameters = Array<Class<*>>(15) { Any::class.java }
        parameters[1] = Function0::class.java
        parameters[10] = Boolean::class.javaPrimitiveType!!
        assertTrue(matchesRoundIcon(parameters, modifier))
        // One UI 8.5 の RoundIcon-3f6hBDE は 10 引数で、単独タイルの判定情報がない。
        assertFalse(matchesRoundIcon(parameters.copyOfRange(0, 10), modifier))
        assertFalse(matchesRoundIcon(parameters.copyOfRange(0, 11), modifier))
        for (index in listOf(0, 1, 10)) {
            assertFalse(matchesRoundIcon(parameters.copyOf().apply { this[index] = String::class.java }, modifier))
        }
        parameters[10] = Boolean::class.javaObjectType
        assertFalse(matchesRoundIcon(parameters, modifier))
    }

    @Test
    fun sliderAndRoundIconMethodsSurviveTheNewCacheGeneration() {
        val track = "drawBidirectionalBarTrackProgressThumbContent-Uzs9YN0"
        val round = "RoundIcon-It-hVyY"
        for (name in listOf("BidirectionalBar-jXKm8Ak", "BidirectionalBar-Ld4roP0")) {
            val stored = GenerationStore.encode(GenerationStore.Result("ready", mapOf(
                "standaloneSliderMethod" to name, "sliderMethod" to "IconProgressBarWithTile-S4AO9yg",
                "sliderTrackMethod" to track, "roundIconMethod" to round,
            )))
            val resolved = bindings(GenerationStore.decode(stored).bindings)
            assertEquals(name, resolved.standaloneSliderMethodName)
            assertEquals("IconProgressBarWithTile-S4AO9yg", resolved.sliderMethodName)
            assertEquals(track, resolved.sliderTrackMethodName)
            assertEquals(round, resolved.roundIconMethodName)
        }
        assertNull(bindings(emptyMap()).standaloneSliderMethodName)
        assertNull(bindings(emptyMap()).sliderTrackMethodName)
        assertNull(bindings(emptyMap()).roundIconMethodName)
        assertEquals("glass-quick-tiles-v4", DexKitConfig.QUICK_TILES_RULE)
    }

    @Test
    fun tooltipIgnoresOnlyTheR8Discriminator() {
        assertTrue(isHeaderTooltip(listOf("f\$0")))
        assertTrue(isHeaderTooltip(listOf(classId, "f\$0")))
        assertFalse(isHeaderTooltip(listOf(classId)))
        assertFalse(isHeaderTooltip(listOf("\$r8\$other", "f\$0")))
        assertFalse(isHeaderTooltip(listOf(classId, "f\$0", "f\$1")))
    }

    @Test
    fun headerActionNeedsExactlyOneIconBesidesTheClassIdWithOrWithoutView() {
        val captures = mapOf(
            "a" to "androidx.compose.material3.TooltipState",
            "b" to "androidx.compose.foundation.interaction.MutableInteractionSource",
            "c" to "kotlinx.coroutines.CoroutineScope",
            "d" to "kotlin.jvm.functions.Function0",
            "f\$8" to "int",
        )
        assertEquals("f\$8", headerActionIcon(captures))
        assertEquals("f\$8", headerActionIcon(captures + ("view" to "android.view.View") + (classId to "int")))
        for (key in captures.keys) assertNull(headerActionIcon(captures - key + (classId to "int")))
        assertNull(headerActionIcon(captures + ("extra" to "int")))
    }

    @Test
    fun mediaPathsSurvivePersistentCacheAndAreRegisteredOnlyOnce() {
        val names = listOf("EmptyMediaPlayerKt\$\$ExternalSyntheticLambda3", "EmptyMediaPlayerKt\$\$ExternalSyntheticLambda6")
        val map = mutableMapOf<String, String?>()
        DexRuntimeCache.putList(map, "emptyMedia", names + names.first())
        val stored = GenerationStore.encode(GenerationStore.Result("ready", map))
        assertEquals(names, bindings(GenerationStore.decode(stored).bindings).emptyMediaClasses)
        assertTrue(bindings(emptyMap()).emptyMediaClasses.isEmpty())
        val incomplete = bindings(mapOf("emptyMedia.count" to "2", "emptyMedia.0" to "one", "simBar" to "sim"))
        assertTrue(incomplete.emptyMediaClasses.isEmpty())
        assertEquals("sim", incomplete.simBarClass)
        assertTrue(DexKitConfig.QUICK_TILES_RULE in DexKitConfig.FEATURE_PREFIXES)
        assertFalse(DexKitConfig.QUICK_TILES_RULE == "glass-quick-tiles-v1")
    }

    @Test
    fun dndPrefersPageLambdaThenSelectsOnlyTheContentRowOnOlderFirmware() {
        val page = details + "DndDetailPageKt"
        val lambda = page + "\$\$ExternalSyntheticLambda4"
        val first = findDndActions({ if (it == page) lambda else null }, { error("不要な再探索") })
        assertEquals(DndActions(lambda, "invoke", 3), bindings(mapOf("dndActions" to first)).dndActions)
        for (owner in listOf(details + "dnd.DndDetailContentKt",
            "com.android.systemui.qs.tiles.impl.dnd.ui.composable.DndDetailContentKt")) {
            val found = findDndActions({ null }, { it == owner })
            assertEquals(DndActions(owner, "DndItem", 5), bindings(mapOf("dndActions" to found)).dndActions)
        }
        assertNull(findDndActions({ null }, { false }))
    }
}
