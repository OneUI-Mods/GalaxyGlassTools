package net.ryuya_dev.galaxyglass

import java.lang.ref.WeakReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class GlassDockAlphaTest {
    private class Node(val parent: Node? = null, var alpha: Float = 1f, var visible: Boolean = true)

    private val host = Node()
    private val row = Node(host)
    private val iconHosts = mutableListOf(WeakReference(row))

    private fun contentAlpha() = computeDockContentAlpha(
        host, iconHosts, { it.parent }, { it.visible }, { it.alpha },
    )

    @Test
    fun draggingOneIconDoesNotHideTheDockOrDuplicateTheRow() {
        val dragged = Node(row)
        val sibling = Node(row)
        iconHosts.clear()
        iconHosts.recordDockIconHost(dragged) { it.parent }
        iconHosts.recordDockIconHost(sibling) { it.parent }
        assertSame(row, iconHosts.single().get())
        dragged.alpha = 0f
        assertEquals(1f, contentAlpha(), 0f)
    }

    @Test
    fun oneUi7FollowsOnlyTheIconRowWhenOpeningAndClosingFolders() {
        for (alpha in listOf(1f, 0.65f, 0f, 0.25f, 1f)) {
            row.alpha = alpha
            assertEquals(alpha, contentAlpha(), 0f)
            assertEquals(alpha, combineDockAlpha(host.alpha, contentAlpha()), 0f)
        }
    }

    @Test
    fun oneUi9AppliesTheHostAlphaOnlyToTheIndependentSurface() {
        for (alpha in listOf(0f, 0.5f, 1f)) {
            host.alpha = alpha
            assertEquals(1f, contentAlpha(), 0f)
            assertEquals(alpha, combineDockAlpha(host.alpha, contentAlpha()), 0f)
        }
    }

    @Test
    fun containerCanChangeWhileTheSurfaceOpacityStaysTheSame() {
        host.alpha = 0.5f
        row.alpha = 0.5f
        assertEquals(0.5f, contentAlpha(), 0f)
        assertEquals(0.25f, combineDockAlpha(host.alpha, contentAlpha()), 0f)
        host.alpha = 1f
        row.alpha = 0.25f
        assertEquals(0.25f, contentAlpha(), 0f)
        assertEquals(0.25f, combineDockAlpha(host.alpha, contentAlpha()), 0f)
    }

    @Test
    fun eachFactorIsClampedBeforeMultiplication() {
        assertEquals(0f, combineDockAlpha(-1f, -1f), 0f)
        assertEquals(0f, combineDockAlpha(1f, -0.1f), 0f)
        assertEquals(0.5f, combineDockAlpha(2f, 0.5f), 0f)
        assertEquals(0.5f, combineDockAlpha(0.5f, 2f), 0f)
        assertEquals(1f, combineDockAlpha(2f, 2f), 0f)
        assertEquals(0f, combineDockAlpha(1f, Float.NaN), 0f)
    }

    @Test
    fun maximumUsesTheWholeVisiblePathOfEachConnectedRow() {
        val group = Node(host, alpha = 0.5f)
        val secondRow = Node(group, alpha = 0.75f)
        iconHosts += WeakReference(secondRow)
        row.alpha = 0.25f
        assertEquals(0.375f, contentAlpha(), 0f)
        group.visible = false
        assertEquals(0.25f, contentAlpha(), 0f)
        row.visible = false
        assertEquals(0f, contentAlpha(), 0f)
    }

    @Test
    fun detachedRowsDoNotOverrideAConnectedHiddenRow() {
        val detached = Node(Node())
        iconHosts += WeakReference(detached)
        row.alpha = 0f
        assertEquals(0f, contentAlpha(), 0f)
    }

    @Test
    fun missingCollectedAndReparentedRowsFallBackToFullOpacity() {
        iconHosts.single().clear()
        assertEquals(1f, contentAlpha(), 0f)
        val detached = Node(Node(), visible = false)
        iconHosts += WeakReference(detached)
        assertEquals(1f, contentAlpha(), 0f)
        iconHosts.clear()
        assertEquals(1f, contentAlpha(), 0f)
    }
}
