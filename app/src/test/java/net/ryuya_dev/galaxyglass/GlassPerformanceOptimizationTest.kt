package net.ryuya_dev.galaxyglass

import android.app.Dialog
import android.util.Log
import android.view.View
import io.github.libxposed.api.XposedInterface.Chain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when` as whenever
import org.mockito.stubbing.Answer
import java.lang.reflect.Method
import java.util.WeakHashMap

class GlassPerformanceOptimizationTest {
    @Test
    fun packedLightingKeysAreDistinctAcrossFieldBoundariesAndProfiles() {
        val dimensions = intArrayOf(0, 1, 0x7fff, 0x8000, 0xfffe, 0xffff)
        val levels = intArrayOf(0, 1, 63, 64, 100, 101, 126, 127)
        val modes = booleanArrayOf(false, true)
        val keys = HashSet<Long>()
        for (profile in GlassMaterial.Profile.entries) {
            for (width in dimensions) for (height in dimensions) {
                for (strength in levels) for (tint in levels) for (dark in modes) {
                    val key = GlassMaterial.packLightingKey(width, height, strength, dark, tint, profile)
                    assertTrue(key in 0L until (1L shl 51))
                    assertTrue(keys.add(key))
                }
            }
        }
        assertEquals(dimensions.size * dimensions.size * levels.size * levels.size * modes.size *
            GlassMaterial.Profile.entries.size, keys.size)
    }

    @Test
    fun outOfRangeLightingFieldsAlwaysUseTheFallback() {
        for (profile in GlassMaterial.Profile.entries) {
            for (invalid in intArrayOf(Int.MIN_VALUE, -1, 65536, Int.MAX_VALUE)) {
                assertEquals(-1L, GlassMaterial.packLightingKey(invalid, 1, 60, false, 50, profile))
                assertEquals(-1L, GlassMaterial.packLightingKey(1, invalid, 60, true, 50, profile))
            }
            for (invalid in intArrayOf(Int.MIN_VALUE, -1, 128, Int.MAX_VALUE)) {
                assertEquals(-1L, GlassMaterial.packLightingKey(1, 1, invalid, false, 50, profile))
                assertEquals(-1L, GlassMaterial.packLightingKey(1, 1, 60, true, invalid, profile))
            }
        }
    }

    @Test
    fun extrasAreCreatedOnlyOnWriteAndPreserveNullEntries() {
        val chain = mock(Chain::class.java)
        whenever(chain.args).thenReturn(emptyList())
        val param = ModernHook.Param(chain)
        val extras = ModernHook.Param::class.java.getDeclaredField("extras").apply { isAccessible = true }
        assertNull(param.getObjectExtra("key"))
        assertNull(extras.get(param))
        val original = Any()
        param.setObjectExtra("key", original)
        val values = extras.get(param) as Map<*, *>
        assertSame(original, param.getObjectExtra("key"))
        param.setObjectExtra("key", "updated")
        assertEquals("updated", param.getObjectExtra("key"))
        param.setObjectExtra("key", null)
        assertNull(param.getObjectExtra("key"))
        assertSame(values, extras.get(param))
        assertTrue(values.containsKey("key"))
    }

    private fun assertBypass(hooks: Collection<ModernHook.Around>) {
        for (hook in hooks) {
            val chain = mock(Chain::class.java)
            val result = Any()
            whenever(chain.proceed()).thenReturn(result)
            assertSame(result, hook.run(chain))
            verify(chain).proceed()
            verifyNoMoreInteractions(chain)
        }
    }

    @Test
    fun pipHooksOnlyReadViewAndArgumentsWhileButtonsAreAttached() {
        val hooks = mutableMapOf<String, ModernHook.Around>()
        val stub = Answer { call ->
            if (call.method.name != "aroundMethod") return@Answer RETURNS_DEFAULTS.answer(call)
            hooks[(call.arguments[0] as Method).name] = call.arguments[1] as ModernHook.Around
            ModernHook.Handle {}
        }
        mockStatic(Log::class.java).use {
            mockStatic(ModernHook::class.java, stub).use {
                val controls = GlassPipControls()
                val view = mock(View::class.java)
                val effect = mock(GlassSystemSurfaceEffect::class.java)
                val hotspot = hooks.getValue("drawableHotspotChanged")
                val pressed = hooks.getValue("setPressed")
                assertBypass(hooks.values)
                controls.attach(view, effect)
                val touch = mock(Chain::class.java)
                whenever(touch.thisObject).thenReturn(view)
                whenever(touch.getArg(0)).thenReturn(12f)
                whenever(touch.getArg(1)).thenReturn(34f)
                hotspot.run(touch)
                verify(touch).proceed()
                verify(effect).setPipHotspot(12f, 34f)
                val press = mock(Chain::class.java)
                whenever(press.thisObject).thenReturn(view)
                whenever(view.isEnabled).thenReturn(true)
                whenever(view.isPressed).thenReturn(true)
                pressed.run(press)
                verify(press).proceed()
                verify(effect).setPipPressed(view, true)
                controls.detach(view)
                assertBypass(hooks.values)
                controls.attach(view, effect)
                controls.close()
                verify(effect).restore(view)
                assertBypass(hooks.values)
            }
        }
    }

    @Test
    fun volumeCloseReleasesEveryHookOnceEvenIfOneFails() {
        // SystemUI の初期化を省き、実際の close() に登録済みフックと空のパネル一覧を渡す。
        val type = GlassVolumePanel::class.java
        val panel = mock(type, CALLS_REAL_METHODS)
        val released = mutableListOf<Int>()
        val handles = MutableList(10) { index ->
            ModernHook.Handle {
                released += index
                if (index == 5) error("解除失敗")
            }
        }
        type.getDeclaredField("handles").apply { isAccessible = true }.set(panel, handles)
        type.getDeclaredField("panels").apply { isAccessible = true }.set(panel, WeakHashMap<Dialog, Any>())
        repeat(2) { panel.close() }
        assertTrue(type.getDeclaredField("retired").apply { isAccessible = true }.getBoolean(panel))
        assertTrue(handles.isEmpty())
        assertEquals((9 downTo 0).toList(), released)
    }
}
