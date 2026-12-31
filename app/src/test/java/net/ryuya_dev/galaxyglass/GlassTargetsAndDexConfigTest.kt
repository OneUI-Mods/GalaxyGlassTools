package net.ryuya_dev.galaxyglass

import net.ryuya_dev.galaxyglass.GlassTargets.HostStartMode
import net.ryuya_dev.galaxyglass.compat.DexKitConfig
import net.ryuya_dev.galaxyglass.compat.DexKitProvider
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassTargetsAndDexConfigTest {
    @Test
    fun targetsRelyOnSdkAndContractsWithoutManufacturerLock() {
        assertFalse(GlassTargets.canCheckHomeGlass(34))
        assertFalse(GlassTargets.supportsFullHomeGlass(34))
        assertFalse(GlassTargets.canCheckSystemGlass(34))
        assertFalse(GlassTargets.supportsSystemGlass(34))
        assertFalse(GlassTargets.canCheckApplicationGlass(34))
        assertFalse(GlassTargets.supportsCaptureGlass(34))

        for (sdk in 35..38) {
            assertTrue("SDK $sdk", GlassTargets.canCheckHomeGlass(sdk))
            assertTrue("SDK $sdk", GlassTargets.supportsFullHomeGlass(sdk))
            assertTrue("SDK $sdk", GlassTargets.canCheckSystemGlass(sdk))
            assertTrue("SDK $sdk", GlassTargets.supportsSystemGlass(sdk))
            assertTrue("SDK $sdk", GlassTargets.canCheckApplicationGlass(sdk))
            assertTrue("SDK $sdk", GlassTargets.supportsCaptureGlass(sdk))
        }
    }

    @Test
    fun hostStartModeEnablesFullHomeFromAndroid15() {
        fun home(sdk: Int) = GlassTargets.resolveHostStartMode(GlassTargets.LAUNCHER, sdk)
        fun systemUi(sdk: Int) = GlassTargets.resolveHostStartMode(GlassTargets.SYSTEM_UI, sdk)

        assertEquals(HostStartMode.DOCK_ONLY, home(34))
        assertEquals(HostStartMode.DISCOVERED_OR_DOCK, systemUi(34))
        for (sdk in 35..38) {
            assertEquals("SDK $sdk", HostStartMode.REVIEWED_PREPARED, home(sdk))
            assertEquals("SDK $sdk", HostStartMode.REVIEWED_PREPARED, systemUi(sdk))
        }
    }

    @Test
    fun reviewedHomeRequiresAndroid17KnownVersionAndOnlyTheStockApk() {
        val apk = "/system/priv-app/TouchWizHome_2017/TouchWizHome_2017.apk"
        fun reviewed(sdk: Int, version: Long = 1800705053L, paths: List<String> = listOf(apk)) =
            DexSymbols.isReviewedStockApk(GlassTargets.LAUNCHER, version, paths, sdk)

        assertFalse(reviewed(35))
        assertFalse(reviewed(36))
        assertTrue(reviewed(37))
        assertTrue(reviewed(38))
        assertFalse(reviewed(37, version = -1L))
        assertFalse(reviewed(37, paths = listOf("/data/app/base.apk")))
        assertFalse(reviewed(37, paths = listOf(apk, "/data/app/split.apk")))
        assertFalse(DexSymbols.isReviewedStock(null))
    }

    @Test
    fun reviewedSystemUiAcceptsOnlySingleStockLocationsFromAndroid15() {
        for (root in listOf("/system_ext", "/system", "/system/system_ext")) {
            val paths = listOf("$root/priv-app/SystemUI/SystemUI.apk")
            assertFalse(DexSymbols.isReviewedStockApk(GlassTargets.SYSTEM_UI, 35L, paths, 34))
            assertTrue(DexSymbols.isReviewedStockApk(GlassTargets.SYSTEM_UI, 35L, paths, 35))
            assertTrue(DexSymbols.isReviewedStockApk(GlassTargets.SYSTEM_UI, 36L, paths, 36))
            assertTrue(DexSymbols.isReviewedStockApk(GlassTargets.SYSTEM_UI, 37L, paths, 37))
            assertFalse(DexSymbols.isReviewedStockApk(GlassTargets.SYSTEM_UI, -1L, paths, 35))
            assertFalse(DexSymbols.isReviewedStockApk(GlassTargets.SYSTEM_UI, 35L, paths + "/data/app/split.apk", 35))
        }
        assertFalse(DexSymbols.isReviewedStockApk(GlassTargets.SYSTEM_UI, 35L, listOf("/data/app/base.apk"), 35))
    }

    @Test
    fun staleSystemUiRequiresReloadButCaptureKeepsItsCompatibilityRange() {
        for (key in listOf("com.android.systemui.glass_quick", GlassSurfaceStage.SYSTEM_STATUS_PREFIX + "test")) {
            assertFalse(hostVersionMatches(key, 105))
            assertTrue(hostVersionMatches(key, 106))
            assertFalse(hostVersionMatches(key, BuildConfig.VERSION_CODE + 1))
        }
        val capture = GlassTargets.CAPTURE + "." + GlassTargets.CAPTURE_SETTING
        assertFalse(hostVersionMatches(capture, 23))
        assertTrue(hostVersionMatches(capture, 24))
        assertTrue(hostVersionMatches(capture, 105))
        assertFalse(hostVersionMatches(GlassTargets.LAUNCHER + ".glass_home", BuildConfig.VERSION_CODE - 1))
        assertTrue(hostVersionMatches(GlassTargets.LAUNCHER + ".glass_home", BuildConfig.VERSION_CODE))
    }

    @Test
    fun initialStartupAndReloadShareTheSameDiscoveryPolicy() {
        for (mode in HostStartMode.entries) {
            assertEquals(HostWait.IMMEDIATE, hostWait(mode, capture = true, homeEdge = false))
            assertEquals(HostWait.IMMEDIATE, hostWait(mode, capture = false, homeEdge = true))
        }
        fun waitFor(mode: HostStartMode) = hostWait(mode, capture = false, homeEdge = false)
        assertEquals(HostWait.IMMEDIATE, waitFor(HostStartMode.DOCK_ONLY))
        assertEquals(HostWait.PREPARED, waitFor(HostStartMode.REVIEWED_PREPARED))
        assertEquals(HostWait.DISCOVERED, waitFor(HostStartMode.DISCOVERED_OR_DOCK))
    }

    private class Observer
    private class Style
    private class Folder {
        fun renamed(model: String, observer: Observer, style: Style, count: Int) = Unit
        fun swapped(model: String, style: Style, observer: Observer, count: Int) = Unit
    }
    private class MissingSetup {
        fun short(model: Any, observer: Observer, style: Style) = Unit
        fun boxed(model: Any, observer: Observer, style: Style, count: Int?) = Unit

        companion object {
            @JvmStatic fun staticSetup(model: Any, observer: Observer, style: Style, count: Int) = Unit
        }
    }
    private class AmbiguousFolder {
        fun first(model: String, observer: Observer, style: Style, count: Int) = Unit
        fun second(model: Any, observer: Observer, style: Style, count: Int) = Unit
    }
    private class LegacyFolder {
        fun renamed(model: Any, manager: com.honeyspace.sdk.BackgroundManager, style: Style, count: Int) = Unit
    }
    private class MixedFolder {
        fun current(model: Any, observer: Observer, style: Style, count: Int) = Unit
        fun legacy(model: Any, manager: com.honeyspace.sdk.BackgroundManager, style: Style, count: Int) = Unit
    }

    @Test
    fun largeFolderSetupRequiresOneMatchingInstanceMethod() {
        fun find(folder: Class<*>) =
            GlassLauncherControls.findLargeFolderSetupMethod(folder, Observer::class.java, Style::class.java)

        assertEquals("renamed", find(Folder::class.java)?.name)
        assertEquals("renamed", find(LegacyFolder::class.java)?.name)
        assertEquals("renamed", GlassLauncherControls.findLargeFolderSetupMethod(
            LegacyFolder::class.java, null, Style::class.java,
        )?.name)
        assertNull(find(MixedFolder::class.java))
        assertNull(find(MissingSetup::class.java))
        assertNull(find(AmbiguousFolder::class.java))
    }

    @Test
    fun stableClassNamesAllowNamedClassesAndNestedTypes() {
        listOf(
            "com.android.systemui.volume.view.standard.VolumePanelWindow",
            "androidx.compose.ui.Modifier",
            "androidx.lifecycle.Lifecycle\$State",
            "com.android.systemui.qs.QSHost",
            "com.samsung.systemui.splugins.SPluginInstanceManager\$PluginContextWrapper",
            "com.example_v2.Test",
        ).forEach { assertTrue(it, DexSymbols.isStableClassName(it)) }
    }

    @Test
    fun stableClassNamesRejectObfuscatedAnonymousAndSyntheticTypes() {
        listOf(
            "B7.e", "ig.m", "vb.j0", "f6.o",
            "com.honeyspace.gesture.presentation.a",
            "com.android.systemui.samsung.quicksetting.ui.panel.SecQuickSettingHeaderKt\$1",
            "com.example.Foo\$\$ExternalSyntheticLambda0",
            "com.example.Window\$\$ExternalSyntheticLambda0",
            "com.example.Window\$ExternalSyntheticLambda0",
            "com.example.Window\$r8\$Lambda",
            "com.example.Window\$a123",
            "com.example.Window\$ABCDEF",
            "com.example.Window\$Foo",
            "com.example.Window\$",
            "com.example.Window\$\$State",
            "com.example.foo123.Window\$1234",
            "com.example.a123", "com.example.ABCD", "com.example.Foo",
            "Window", "example.Window", "a.example.Window", "com.Example.Window",
            "com.1example.Window", "com.ex-ample.Window", "com..Window", "com.example.",
        ).forEach { assertFalse(it, DexSymbols.isStableClassName(it)) }
    }

    @Test
    fun dexKitConfigContainsOnlyActiveTargetsAndSupportsSdk35Plus() {
        assertEquals(DexKitConfig.TARGETS, DexKitConfig.CLASSES_BY_TARGET.keys)
        assertFalse("com.samsung.android.app.homestar" in DexKitConfig.CLASSES_BY_TARGET)
        assertFalse("com.samsung.android.app.dressroom" in DexKitConfig.CLASSES_BY_TARGET)
        assertFalse("com.android.settings" in DexKitConfig.CLASSES_BY_TARGET)
        assertFalse("com.samsung.android.app.smartcapture" in DexKitConfig.CLASSES_BY_TARGET)

        assertTrue(DexKitConfig.targetPackagesForSdk(34).isEmpty())
        assertEquals(DexKitConfig.TARGETS, DexKitConfig.targetPackagesForSdk(35))
        assertEquals(DexKitConfig.TARGETS, DexKitConfig.targetPackagesForSdk(36))
        assertEquals(DexKitConfig.TARGETS, DexKitConfig.targetPackagesForSdk(37))
        assertEquals(DexKitConfig.TARGETS, DexKitConfig.targetPackagesForSdk(38))
    }

    @Test
    fun identityKeyIncludesPipeBeforePaths() {
        val key = DexKitProvider.buildIdentityKey(
            schema = 2,
            moduleVersion = 83L,
            profileHash = "hash",
            sdkInt = 36,
            fingerprint = "fp",
            pkg = "com.android.systemui",
            targetVersion = 36L,
            lastUpdateTime = 1700000123L,
            pathEntries = listOf("/system/SystemUI.apk:10:20"),
        )
        assertTrue(key.contains("|1700000123|/system/SystemUI.apk:10:20"))
    }

    @Test
    fun profileSelectionFallsBackToClosestReviewedProfileForSdk35And36() {
        val entries = listOf(
            "com.android.systemui" to 37,
            "com.sec.android.app.launcher" to 37,
            "com.sec.android.app.launcher" to 37,
        )
        val sdk35 = DexKitProvider.selectProfileIndices(entries, "com.android.systemui", 35)
        assertEquals(listOf(0), sdk35)

        val sdk36 = DexKitProvider.selectProfileIndices(entries, "com.sec.android.app.launcher", 36)
        assertEquals(listOf(1, 2), sdk36)

        val unknown = DexKitProvider.selectProfileIndices(entries, "com.example.unknown", 36)
        assertTrue(unknown.isEmpty())
    }
}
