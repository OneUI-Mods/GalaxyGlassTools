package net.ryuya_dev.galaxyglass

import android.graphics.drawable.Drawable
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when` as whenever

@Suppress("UNUSED_PARAMETER")
class GlassPopupLifecycleTest {
    open class Parent {
        protected open fun onDetachedFromWindow() = Unit
    }

    class LegacyMorph : Parent()
    class ModernMorph : Parent() {
        override fun onDetachedFromWindow() = Unit
    }

    @Test
    fun morphNeverHooksParentAndTracksOnlyTheCurrentPlate() {
        assertNull(resolveMorphDetach(LegacyMorph::class.java))
        assertEquals(ModernMorph::class.java, resolveMorphDetach(ModernMorph::class.java)?.declaringClass)
        val first = mock(View::class.java)
        val second = mock(View::class.java)
        val released = mutableListOf<View>()
        lateinit var attachment: MorphAttachment
        attachment = MorphAttachment {
            released += it
            attachment.clear()
        }
        repeat(2) { attachment.attach(first, listen = true) }
        verify(first).addOnAttachStateChangeListener(attachment)
        attachment.attach(second, listen = true)
        verify(first).removeOnAttachStateChangeListener(attachment)
        attachment.onViewDetachedFromWindow(first)
        assertSame(second, attachment.get())
        verify(second).addOnAttachStateChangeListener(attachment)
        attachment.onViewDetachedFromWindow(second)
        attachment.clear()
        verify(second).removeOnAttachStateChangeListener(attachment)
        assertNull(attachment.get())
        assertEquals(listOf(second), released)
        val modern = mock(View::class.java)
        attachment.attach(modern, listen = false)
        attachment.clear()
        verifyNoInteractions(modern)
    }

    @Test
    fun restoringStockOnlyClearsTheOwningPlateCallback() {
        val stock = mock(Drawable::class.java)
        val owner = mock(Drawable.Callback::class.java)
        val replacement = mock(Drawable.Callback::class.java)
        whenever(stock.callback).thenReturn(replacement, owner)
        releasePlateCallback(stock, owner)
        verify(stock, never()).callback = null
        releasePlateCallback(stock, owner)
        verify(stock).callback = null
    }

    class Row {
        var pinned = false
        var leaving = false
        fun isPinned() = pinned
        fun isHeadsUpAnimatingAway() = leaving
        fun setHeadsUpAnimatingAway(value: Boolean) { leaving = value }
    }
    class Entry(@JvmField var row: Row? = Row())
    open class Legacy {
        @JvmField var mEntry: Entry? = Entry()
        open fun setRowPinned(value: Boolean) { mEntry?.row?.pinned = value }
    }
    class Phone : Legacy() {
        override fun setRowPinned(value: Boolean) = super.setRowPinned(value)
    }
    class Modern {
        @JvmField val mEntry = Entry()
        fun setRowPinnedStatus(status: Int) = Unit
    }
    enum class PinnedStatus { PINNED, UNPINNED }
    class Typed {
        @JvmField val mEntry = Entry()
        fun setRowPinnedStatus(status: PinnedStatus) = Unit
    }
    class MissingEntry {
        fun setRowPinnedStatus(status: Int) = Unit
    }
    class WrongLegacy {
        @JvmField val mEntry = Entry()
        fun setRowPinned(status: Int) = Unit
    }

    private fun resolve(modern: Class<*>?, base: Class<*>?, phone: Class<*>? = null) =
        HeadsUpLifecycle.resolve { name ->
            when (name.removePrefix("com.android.systemui.statusbar.")) {
                "notification.headsup.HeadsUpManagerImpl\$HeadsUpEntry" -> modern
                "policy.BaseHeadsUpManager\$HeadsUpEntry" -> base
                "phone.HeadsUpManagerPhone\$HeadsUpEntryPhone" -> phone
                else -> error(name)
            } ?: throw ClassNotFoundException(name)
        }

    @Test
    fun headsUpPrefersModernStatusAndRejectsIncompleteContracts() {
        for (type in listOf(Modern::class.java, Typed::class.java)) {
            val contract = requireNotNull(resolve(type, Legacy::class.java, Phone::class.java))
            assertEquals(type, contract.setters.single().declaringClass)
        }
        assertNull(resolve(MissingEntry::class.java, WrongLegacy::class.java))
        assertNull(resolve(null, null))
        assertEquals(Legacy::class.java, resolve(null, Legacy::class.java)?.setters?.single()?.declaringClass)
    }

    @Test
    fun inheritedEntryAndPhoneOverrideAreProcessedOnceAfterPinAndUnpin() {
        val contract = requireNotNull(resolve(MissingEntry::class.java, Legacy::class.java, Phone::class.java))
        val phone = Phone()
        val base = Legacy()
        val (childSetter, baseSetter) = contract.setters
        assertSame(base.mEntry?.row, contract.rowAfterPin(baseSetter, base))
        assertNull(contract.rowAfterPin(baseSetter, phone))
        childSetter.invoke(phone, true)
        val row = requireNotNull(contract.rowAfterPin(childSetter, phone))
        assertSame(phone.mEntry?.row, row)
        assertEquals(true, contract.pinned.invoke(row))
        contract.setLeaving.invoke(row, true)
        childSetter.invoke(phone, false)
        assertEquals(false, contract.pinned.invoke(row))
        assertEquals(true, contract.leaving.invoke(row))
        phone.mEntry?.row = null
        assertNull(contract.rowAfterPin(childSetter, phone))
        phone.mEntry = null
        assertNull(contract.rowAfterPin(childSetter, phone))
    }

    class LegacyMenu(@JvmField var mMenuState: Int)
    class ModernMenu(@JvmField var mMenuState: Int, @JvmField var mPendingMenuState: Int)

    @Test
    fun pipPendingStatePreventsHidingOnlyWhenAvailableAndActive() {
        val old = PipMenuState(LegacyMenu::class.java)
        assertTrue(old.idle(LegacyMenu(0)))
        assertFalse(old.idle(LegacyMenu(1)))
        val current = PipMenuState(ModernMenu::class.java)
        assertTrue(current.idle(ModernMenu(0, 0)))
        assertFalse(current.idle(ModernMenu(0, 1)))
        assertFalse(current.idle(ModernMenu(1, 0)))
    }
}
