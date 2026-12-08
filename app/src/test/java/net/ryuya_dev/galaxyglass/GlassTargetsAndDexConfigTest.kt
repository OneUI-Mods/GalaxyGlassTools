package net.ryuya_dev.galaxyglass

import net.ryuya_dev.galaxyglass.compat.DexKitConfig
import net.ryuya_dev.galaxyglass.compat.DexKitProvider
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

        assertFalse(GlassTargets.canCheckSystemGlass(36))
        assertTrue(GlassTargets.canCheckSystemGlass(37))
        assertTrue(GlassTargets.supportsSystemGlass(38))

        assertFalse(GlassTargets.supportsCaptureGlass(35))
        assertTrue(GlassTargets.supportsCaptureGlass(36))
        assertTrue(GlassTargets.supportsCaptureGlass(37))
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
