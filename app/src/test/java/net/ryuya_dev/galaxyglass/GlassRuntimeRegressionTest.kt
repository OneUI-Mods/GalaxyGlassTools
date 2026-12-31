package net.ryuya_dev.galaxyglass

import java.util.concurrent.Executor
import net.ryuya_dev.galaxyglass.compat.DexKitConfig
import net.ryuya_dev.galaxyglass.compat.DexRuntimeCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassRuntimeRegressionTest {
    @Test
    fun captureUsesDifferentGuardRecordsForEachProcess() {
        val capture = GlassTargets.CAPTURE
        val recorder = "$capture:screenrecorder"
        assertEquals(CrashGuard.FILE, CrashGuard.captureFile(capture))
        assertFalse(CrashGuard.matchesExit(recorder, 100L, capture, 110L))
        assertFalse(CrashGuard.matchesExit(capture, 100L, recorder, 110L))
        assertFalse(CrashGuard.matchesExit(recorder, 100L, recorder, 99L))
        assertTrue(CrashGuard.matchesExit(recorder, 100L, recorder, 110L))
        assertNotEquals(CrashGuard.captureFile(capture), CrashGuard.captureFile(recorder))
        assertNotEquals(CrashGuard.captureFile(recorder), CrashGuard.captureFile("$capture:other"))
        assertThrows(IllegalArgumentException::class.java) { CrashGuard.captureFile("$capture:../other") }
        assertThrows(IllegalArgumentException::class.java) { CrashGuard.captureFile(GlassTargets.SYSTEM_UI) }
    }

    @Test
    fun captureReportsTheFirstDrawAgainAfterReenable() {
        val events = mutableListOf<String>()
        val drawing = GlassCaptureRuntime.DrawState { events += it }
        drawing.update(true)
        assertTrue(drawing.didDraw())
        drawing.update(true)
        assertFalse(drawing.didDraw())
        drawing.update(false)
        assertFalse(drawing.didDraw())
        drawing.update(true)
        assertTrue(drawing.didDraw())
        assertEquals(listOf("READY", "DRAWN", "OFF", "READY", "DRAWN"), events)
    }

    @Test
    fun failedEpochOrStatusCommitDoesNotReportSuccess() {
        assertFalse(ConfigProvider.commitGuardReset({ false }, { error("解除時刻を保存できていない") }))
        assertFalse(ConfigProvider.commitGuardReset({ true }, { false }))
        assertTrue(ConfigProvider.commitGuardReset({ true }, { true }))
    }

    @Test
    fun quickTargetsAreAddedOnceAfterDiscoveryForTheCurrentOwnerOnly() {
        val previousCheck = DexRuntimeCache.mainThreadCheck
        val previousWorker = DexRuntimeCache.workerOverride
        DexRuntimeCache.clearForTest()
        try {
            val worker = mutableListOf<Runnable>()
            val main = mutableListOf<() -> Unit>()
            DexRuntimeCache.mainThreadCheck = { true }
            DexRuntimeCache.workerOverride = Executor { worker += it }
            val registration = QuickTileRegistration<Any>()
            val host = Any()
            registration.attach(host)
            val options = GlassAppearance(quick = true)
            val installed = mutableListOf<String>()
            val targets = mapOf("simBar" to "SIM", "securityFooter" to "Footer", "dndActions" to "DND")
            val ready = {
                main.add {
                    registration.apply(host, options) {
                        val found = DexRuntimeCache.runOffMainOrSync("apk", DexKitConfig.QUICK_TILES_RULE, null) {
                            error("完了通知後の再解析")
                        }
                        installed += checkNotNull(found).values.filterNotNull()
                    }
                }
                Unit
            }
            repeat(2) {
                assertNull(DexRuntimeCache.runOffMainOrSync("apk", DexKitConfig.QUICK_TILES_RULE, null, ready) { targets })
            }
            assertTrue(main.isEmpty())
            worker.single().run()
            assertTrue(installed.isEmpty())
            repeat(2) { main.single().invoke() }
            assertEquals(targets.values.toList(), installed)
            registration.apply(host, options.copy(volume = true)) { installed += "Volume" }
            registration.apply(host, options.copy(volume = true)) { error("二重登録") }
            registration.attach(Any())
            main.single().invoke()
            registration.retire()
            main.single().invoke()
            assertEquals(4, installed.size)
        } finally {
            DexRuntimeCache.workerOverride = previousWorker
            DexRuntimeCache.mainThreadCheck = previousCheck
            DexRuntimeCache.clearForTest()
        }
    }

    @Test
    fun disabledQuickFeaturesWaitForReenable() {
        val registration = QuickTileRegistration<Any>()
        val host = Any()
        registration.attach(host)
        val disabled = GlassAppearance(notifications = true)
        assertFalse(QuickTileRegistration.enabled(disabled))
        assertTrue(QuickTileRegistration.enabled(disabled.copy(systemSurfaces = true)))
        assertTrue(QuickTileRegistration.enabled(disabled.copy(volume = true)))
        registration.apply(host, disabled) { error("全機能無効") }
        registration.apply(host, disabled.copy(quick = true, strength = 0)) { error("強度ゼロ") }
        var count = 0
        registration.apply(host, disabled.copy(quick = true)) { count++ }
        registration.retire()
        registration.apply(host, disabled.copy(volume = true)) { count++ }
        assertEquals(1, count)
    }

    @Test
    fun popupRestorationRetainsOnlyTheEditorFill() {
        val names = listOf("power_overflow", "quick_panel_edit_popup", "user_switcher_popup", "quick_panel_tooltip")
        for (name in names) {
            val popup = checkNotNull(GlassSystemCatalog.popupSurface(name))
            assertEquals(name, popup.name)
            val target = popup.targets.single()
            assertEquals(0, target.id)
            assertEquals(22, target.cornerDp)
            assertEquals(name == "quick_panel_edit_popup", target.keepFill)
            assertFalse(popup.dialog || popup.lockScreen)
        }
        assertNull(GlassSystemCatalog.popupSurface("unknown"))
    }

    private open class WindowBase {
        private val mBackgroundBlurRadius = 7
    }
    private class WindowChild : WindowBase()
    private class OtherWindow {
        private val mBackgroundBlurRadius = 15
    }
    private class WrongType {
        private val mBackgroundBlurRadius = "unknown"
    }

    @Test
    fun windowBlurSearchUsesTheActualHierarchyAndCachesPerType() {
        val child = WindowChild()
        val field = checkNotNull(WindowBlurRadius.field(child.javaClass))
        assertEquals(WindowBase::class.java, field.declaringClass)
        assertEquals(7, field.getInt(child))
        assertSame(field, WindowBlurRadius.field(child.javaClass))
        assertEquals(15, WindowBlurRadius.field(OtherWindow::class.java)?.getInt(OtherWindow()))
        assertNull(WindowBlurRadius.field(WrongType::class.java))
        assertNull(WindowBlurRadius.field(Any::class.java))
    }

    @Test
    fun unknownViewTypeIsWalkedOnlyOnceAndZeroIsAValidRole() {
        var lookups = 0
        val cache = ViewRoleCache {
            lookups++
            if (it == WindowBase::class.java.name) 0 else null
        }
        repeat(5) { assertNull(cache.resolve(OtherWindow::class.java)) }
        assertEquals(2, lookups)
        repeat(5) { assertEquals(0, cache.resolve(WindowChild::class.java)) }
        assertEquals(4, lookups)
    }
}
