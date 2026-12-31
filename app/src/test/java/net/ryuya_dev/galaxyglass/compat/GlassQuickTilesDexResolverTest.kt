package net.ryuya_dev.galaxyglass.compat

import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.DndActions
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.bindings
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.findDndActions
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.headerActionIcon
import net.ryuya_dev.galaxyglass.compat.GlassQuickTilesDexResolver.isHeaderTooltip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassQuickTilesDexResolverTest {
    private val classId = "\$r8\$classId"
    private val details = "com.android.systemui.samsung.quicksetting.ui.details."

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
