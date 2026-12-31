package net.ryuya_dev.galaxyglass

import android.content.Intent
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.View
import com.honeyspace.ui.common.iconview.FolderIconSupplier
import com.honeyspace.ui.common.iconview.FolderIconViewImpl
import com.honeyspace.ui.common.iconview.IconViewImpl
import io.github.libxposed.api.XposedInterface.Chain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.same
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when` as whenever
import org.mockito.stubbing.Answer
import java.lang.reflect.Method

class GlassRetirementTest {
    /** Android や SystemUI の初期化を省いた実装に、テスト対象の状態だけを渡す。 */
    private fun Any.inject(name: String, value: Any) {
        javaClass.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    @Test
    fun unlockRefreshesBothQuickImplementationsUnlessRetired() {
        val host = mock(GlassHost::class.java, CALLS_REAL_METHODS)
        val compose = mock(GlassQuickTiles::class.java)
        val legacy = mock(GlassLegacyQuickTiles::class.java)
        host.inject("quick", compose)
        host.inject("legacyQuick", legacy)
        host.onScreenEvent(Intent.ACTION_USER_PRESENT)
        host.inject("retired", true)
        host.onScreenEvent(Intent.ACTION_USER_PRESENT)
        verify(compose).refresh()
        verify(legacy).refresh()
    }

    @Test
    fun lateWindowStateUpdateIsIgnoredAndOnlyOwnedMessagesAreCancelled() {
        val handler = mock(Handler::class.java)
        val events = mutableListOf<String>()
        val updates = LockScreenUpdates(handler) { events += "changed" }
        updates.post { events += "initial" }
        updates.notifyChanged()
        val task = ArgumentCaptor.forClass(Runnable::class.java)
        verify(handler, times(2)).postDelayed(task.capture(), same(updates), eq(0L))
        task.allValues.forEach(Runnable::run)
        repeat(2) { updates.close() }
        task.allValues.forEach(Runnable::run)
        updates.post { error("退避後の再登録") }
        updates.notifyChanged()
        assertEquals(listOf("initial", "changed"), events)
        assertTrue(updates.retired)
        verify(handler, times(2)).postDelayed(task.capture(), same(updates), eq(0L))
        verify(handler).removeCallbacksAndMessages(updates)
    }

    @Test
    fun pipRetiresAttachedButtonsOnceAndIgnoresLateAttachments() {
        val hook = mock(ModernHook.Handle::class.java)
        val stub = Answer { call ->
            if (call.method.name == "aroundMethod") hook else RETURNS_DEFAULTS.answer(call)
        }
        mockStatic(Log::class.java).use {
            mockStatic(ModernHook::class.java, stub).use {
                val controls = GlassPipControls()
                val attached = mock(View::class.java)
                val removed = mock(View::class.java)
                val effect = mock(GlassSystemSurfaceEffect::class.java)
                repeat(2) { controls.attach(attached, effect) }
                controls.attach(removed, effect)
                controls.detach(removed)
                repeat(2) { controls.close() }
                val late = mock(GlassSystemSurfaceEffect::class.java)
                controls.attach(attached, late)
                verifyNoInteractions(late)
                verify(effect).restore(attached)
                verify(effect, times(0)).restore(removed)
                verify(hook, times(2)).unhook()
            }
        }
    }

    @Test
    fun folderRetirementCancelsPreviewAndDetachesEvenWhenOneUnhookFails() {
        val hooks = linkedMapOf<String, ModernHook.Around>()
        val released = mutableListOf<String>()
        val stub = Answer { call ->
            if (call.method.name != "aroundMethod") return@Answer RETURNS_DEFAULTS.answer(call)
            val name = (call.arguments[0] as Method).name
            hooks[name] = call.arguments[1] as ModernHook.Around
            ModernHook.Handle {
                released += name
                if (name == "get") error("解除失敗")
            }
        }
        val host = mock(FolderIconViewImpl::class.java)
        val display = mock(Display::class.java)
        val canvas = mock(Canvas::class.java)
        whenever(host.display).thenReturn(display)
        whenever(host.isAttachedToWindow).thenReturn(true)
        whenever(host.getAncestorTypeForAnim()).thenReturn(IconViewImpl.Ancestor.HOME)
        whenever(canvas.isHardwareAccelerated).thenReturn(true)
        val get = mock(Chain::class.java)
        val stock = mock(BitmapDrawable::class.java)
        whenever(get.thisObject).thenReturn(FolderIconSupplier())
        whenever(get.proceed()).thenReturn(stock)
        val draw = mock(Chain::class.java)
        whenever(draw.thisObject).thenReturn(host)
        whenever(draw.args).thenReturn(listOf(canvas))
        whenever(draw.proceed()).thenAnswer { hooks.getValue("get").run(get) }
        val scheduler = mock(Choreographer::class.java)
        mockStatic(Choreographer::class.java).use { api ->
            api.`when`<Choreographer> { Choreographer.getInstance() }.thenReturn(scheduler)
            mockStatic(ModernHook::class.java, stub).use {
                val loader = checkNotNull(javaClass.classLoader)
                val icons = GlassFolderIcons(loader, { 50 }, { false }, mock(GlassMaterial::class.java)) {}
                repeat(2) { hooks.getValue("onDraw").run(draw) }
                assertFalse(icons.idleForHotReload())
                val frame = ArgumentCaptor.forClass(Choreographer.FrameCallback::class.java)
                verify(scheduler).postFrameCallback(frame.capture())
                repeat(2) { icons.close() }
                verify(scheduler).removeFrameCallback(frame.value)
                frame.value.doFrame(1L)
                icons.refresh()
                verify(host).invalidate()
                assertTrue(icons.idleForHotReload())
                assertEquals(hooks.keys.toList().asReversed(), released)
            }
        }
    }
}
