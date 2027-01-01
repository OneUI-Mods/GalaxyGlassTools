package net.ryuya_dev.galaxyglass

import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when` as whenever

class GlassNowBarCardsTest {
    private class Node(val id: Int, vararg val children: Node) {
        var shown = true
    }

    private val names = mapOf(
        ITEM to "nowbar_item_root_view",
        BORDER to "nowbar_card_border_stroke_view",
        BACKGROUND to "nowbar_cardview_background",
        SETTINGS to "nowbar_card_settings_container",
        MPSM to "nowbar_cardview_mpsm_background",
    )
    private val ids = NowBarIdCache<Map<Int, String>> { resources, id -> resources.getValue(id) }
    private val selector = object : NowBarCardSelector<Node>() {
        override fun part(node: Node) = ids.part(names, node.id)
        override fun visible(node: Node) = node.shown
        override fun childCount(node: Node) = node.children.size
        override fun childAt(node: Node, index: Int) = node.children[index]
    }

    private fun targets(vararg children: Node) = buildList {
        selector.collect(Node(View.NO_ID, *children), this)
    }

    @Test
    fun cardScopeIsLockOnlyAndDoesNotRequireAPluginLayoutId() {
        val spec = GlassSystemCatalog.nowBarCard
        assertEquals("lockscreen_now_bar_card", spec.name)
        assertTrue(GlassSystemCatalog.isDiagnosticName(spec.name))
        assertTrue(spec.lockScreen)
        assertFalse(spec.dialog)
        assertTrue(spec.targets.isEmpty())
        assertTrue(GlassSystemCatalog.resolve { _, _, _ -> 0 }.isEmpty())
    }

    @Test
    fun eachCardGetsOnlyItsFirstVisibleBorderRegardlessOfOrder() {
        val first = Node(BORDER)
        val second = Node(BORDER)
        val left = Node(ITEM, Node(BACKGROUND), Node(View.NO_ID, first, Node(BORDER)))
        val right = Node(ITEM, second, Node(BACKGROUND))
        assertEquals(listOf(first, second), targets(Node(BORDER), left, right))
    }

    @Test
    fun hiddenOrMissingBordersFallBackOnlyToVisibleBackgrounds() {
        val border = Node(BORDER)
        val background = Node(BACKGROUND)
        val legacy = Node(BACKGROUND)
        val item = Node(ITEM, background, border)
        border.shown = false
        assertEquals(listOf(background, legacy), targets(item, Node(ITEM, legacy)))
        background.shown = false
        assertTrue(targets(item, Node(BORDER)).isEmpty())
        border.shown = true
        assertEquals(listOf(border), targets(item))
    }

    @Test
    fun measuredBorderTakesOverWithoutResolvingTheSamePluginIdsAgain() {
        val resources = mock(Resources::class.java)
        fun target(id: Int) = mock(View::class.java).also { view ->
            whenever(view.resources).thenReturn(resources)
            whenever(view.id).thenReturn(id)
            whenever(resources.getResourceEntryName(id)).thenReturn(names.getValue(id))
            whenever(view.isShown).thenReturn(true)
            whenever(view.width).thenReturn(240)
            whenever(view.height).thenReturn(60)
        }
        val border = target(BORDER)
        val background = target(BACKGROUND)
        val root = mock(ViewGroup::class.java)
        whenever(root.resources).thenReturn(resources)
        whenever(root.id).thenReturn(View.NO_ID)
        whenever(root.childCount).thenReturn(2)
        whenever(root.getChildAt(0)).thenReturn(background)
        whenever(root.getChildAt(1)).thenReturn(border)
        val cards = GlassNowBarCards()
        fun current() = buildList { cards.collect(root, this) }.single()
        whenever(border.width).thenReturn(0)
        assertEquals(background, current())
        whenever(border.width).thenReturn(240)
        whenever(border.height).thenReturn(0)
        assertEquals(background, current())
        whenever(border.height).thenReturn(60)
        assertEquals(border, current())
        whenever(border.isShown).thenReturn(false)
        assertEquals(background, current())
        verify(resources).getResourceEntryName(BORDER)
        verify(resources).getResourceEntryName(BACKGROUND)
    }

    @Test
    fun switchingAndRemovingCardsDoesNotReuseThePreviousTarget() {
        val background = Node(BACKGROUND)
        val border = Node(BORDER)
        val replacement = Node(BORDER)
        assertTrue(targets().isEmpty())
        assertEquals(listOf(background), targets(Node(ITEM, background)))
        assertEquals(listOf(border), targets(Node(ITEM, background, border)))
        assertEquals(listOf(replacement), targets(Node(ITEM, replacement)))
        assertTrue(targets().isEmpty())
    }

    @Test
    fun withoutItemsTheWholeBarHasOnlyOneFallbackTarget() {
        val border = Node(BORDER)
        val background = Node(BACKGROUND)
        assertEquals(listOf(border), targets(background, Node(View.NO_ID, border), Node(BORDER)))
        assertEquals(listOf(background), targets(background, Node(BACKGROUND)))
        assertTrue(targets(Node(ITEM), background).isEmpty())
    }

    @Test
    fun settingsAndPowerSavingSubtreesCannotSupplyCardsOrBorders() {
        val settings = Node(SETTINGS, Node(ITEM, Node(BORDER)))
        val powerSaving = Node(MPSM, Node(BACKGROUND))
        assertTrue(targets(settings, powerSaving).isEmpty())
        val background = Node(BACKGROUND)
        assertEquals(listOf(background), targets(Node(ITEM, settings, powerSaving, background)))
    }

    @Test
    fun cacheScopesDynamicIdsToResourcesAndSkipsFrameworkAndMissingIds() {
        val first = Any()
        val second = Any()
        val otherBorder = 0x750a0042
        val missing = 0x7d0a0099
        val calls = mutableListOf<Int>()
        val cache = NowBarIdCache<Any> { resources, id ->
            calls += id
            if (id == missing) error("未解決のリソース")
            names.getValue(if (resources === first) BORDER else BACKGROUND)
        }
        repeat(3) {
            for (id in listOf(View.NO_ID, 0, 0x01020002, missing)) {
                assertEquals(NowBarPart.OTHER, cache.part(first, id))
            }
            assertEquals(NowBarPart.BORDER, cache.part(first, BORDER))
            assertEquals(NowBarPart.BORDER, cache.part(first, otherBorder))
            assertEquals(NowBarPart.BACKGROUND, cache.part(second, BORDER))
        }
        assertEquals(listOf(missing, BORDER, otherBorder, BORDER), calls)
        cache.clear()
        assertEquals(NowBarPart.BORDER, cache.part(first, BORDER))
        assertEquals(5, calls.size)
    }

    private companion object {
        const val ITEM = 0x7d0a0001
        const val BORDER = 0x7d0a0002
        const val BACKGROUND = 0x7d0a0003
        const val SETTINGS = 0x7d0a0004
        const val MPSM = 0x7d0a0005
    }
}
