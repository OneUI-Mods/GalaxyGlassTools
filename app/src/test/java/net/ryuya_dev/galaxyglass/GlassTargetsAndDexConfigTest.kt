package net.ryuya_dev.galaxyglass

import net.ryuya_dev.galaxyglass.GlassTargets.HostStartMode
import net.ryuya_dev.galaxyglass.compat.DexKitConfig
import net.ryuya_dev.galaxyglass.compat.DexKitProvider
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassTargetsAndDexConfigTest {
    @Test
    fun targetsRelyOnSdkAndContractsWithoutManufacturerLock() {
        assertFalse(GlassTargets.canCheckHomeGlass(34))
        assertTrue(GlassTargets.canCheckHomeGlass(35))
        assertTrue(GlassTargets.canCheckHomeGlass(36))
        assertTrue(GlassTargets.canCheckHomeGlass(37))

        assertFalse(GlassTargets.supportsFullHomeGlass(35))
        assertFalse(GlassTargets.supportsFullHomeGlass(36))
        assertTrue(GlassTargets.supportsFullHomeGlass(37))

        assertFalse(GlassTargets.canCheckSystemGlass(35))
        assertFalse(GlassTargets.supportsSystemGlass(35))
        for (sdk in 36..38) {
            assertTrue(GlassTargets.canCheckSystemGlass(sdk))
            assertTrue(GlassTargets.supportsSystemGlass(sdk))
        }

        assertFalse(GlassTargets.supportsCaptureGlass(35))
        assertTrue(GlassTargets.supportsCaptureGlass(36))
        assertTrue(GlassTargets.supportsCaptureGlass(37))
    }

    @Test
    fun hostStartModeKeepsAndroid16HomeOnDockContract() {
        fun home(sdk: Int) = GlassTargets.resolveHostStartMode(GlassTargets.LAUNCHER, sdk)
        fun systemUi(sdk: Int) = GlassTargets.resolveHostStartMode(GlassTargets.SYSTEM_UI, sdk)

        assertEquals(HostStartMode.DOCK_ONLY, home(35))
        assertEquals(HostStartMode.DOCK_ONLY, home(36))
        assertEquals(HostStartMode.REVIEWED_PREPARED, home(37))
        assertEquals(HostStartMode.DISCOVERED_OR_DOCK, systemUi(35))
        assertEquals(HostStartMode.REVIEWED_PREPARED, systemUi(36))
        assertEquals(HostStartMode.REVIEWED_PREPARED, systemUi(37))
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
