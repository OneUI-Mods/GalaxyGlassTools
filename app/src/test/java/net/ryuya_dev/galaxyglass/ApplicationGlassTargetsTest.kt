package net.ryuya_dev.galaxyglass

import android.content.pm.ApplicationInfo.FLAG_HAS_CODE
import android.content.pm.ApplicationInfo.FLAG_SYSTEM
import android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApplicationGlassTargetsTest {
    private val manuallyScopedGoogleApps = listOf(
        "com.android.vending",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.apps.walletnfcrel",
    )

    @Test
    fun skipsIsolatedSystemAndNonUiPlayServicesProcesses() {
        val chrome = "com.android.chrome"
        val playServices = "com.google.android.gms"
        assertFalse(ApplicationGlassTargets.allowsProcess(chrome, "$chrome:sandboxed_process0", isolated = true))
        assertFalse(ApplicationGlassTargets.allowsProcess(chrome, "system"))
        assertFalse(ApplicationGlassTargets.allowsProcess(chrome, "system_server"))
        for (process in listOf("$playServices:unstable", "$playServices.persistent", "$playServices:snet")) {
            assertFalse(process, ApplicationGlassTargets.allowsProcess(playServices, process))
            assertTrue(process, ApplicationGlassTargets.allowsProcess("example.app", process))
        }
        for (name in listOf("example.app", chrome, playServices, "com.android.vending")) {
            assertTrue(name, ApplicationGlassTargets.allowsProcess(name, name))
        }
        assertTrue(ApplicationGlassTargets.allowsProcess(playServices, "$playServices:ui"))
    }

    @Test
    fun listsOnlyRiskyPackagesOnceInSortedOrder() {
        val scoped = manuallyScopedGoogleApps + "com.android.settings" + manuallyScopedGoogleApps.reversed()
        assertEquals(manuallyScopedGoogleApps.sorted(), ApplicationGlassTargets.riskyScopedPackages(scoped))
        assertTrue(ApplicationGlassTargets.riskyScopedPackages(GlassTargets.HOSTS).isEmpty())
    }

    @Test
    fun promptsOnlyForUnacknowledgedPackagesAndResetsRemovedOnes() {
        val store = "com.android.vending"
        val services = "com.google.android.gms"
        val initial = ApplicationGlassTargets.evaluateRiskyScopePrompt(listOf(store), emptySet())
        assertTrue(initial.shouldPrompt)
        assertTrue(initial.nextAcknowledged.isEmpty())

        val kept = ApplicationGlassTargets.evaluateRiskyScopePrompt(listOf(store, "example.app"), setOf(store))
        assertFalse(kept.shouldPrompt)
        assertEquals(setOf(store), kept.nextAcknowledged)

        val both = setOf(store, services)
        val added = ApplicationGlassTargets.evaluateRiskyScopePrompt(both, kept.nextAcknowledged)
        assertTrue(added.shouldPrompt)
        assertEquals(setOf(store), added.nextAcknowledged)

        val partial = ApplicationGlassTargets.evaluateRiskyScopePrompt(listOf(services), both)
        assertFalse(partial.shouldPrompt)
        assertEquals(setOf(services), partial.nextAcknowledged)
        assertTrue(ApplicationGlassTargets.evaluateRiskyScopePrompt(both, partial.nextAcknowledged).shouldPrompt)

        val removed = ApplicationGlassTargets.evaluateRiskyScopePrompt(emptyList(), setOf(store))
        assertFalse(removed.shouldPrompt)
        assertTrue(removed.nextAcknowledged.isEmpty())
        assertTrue(ApplicationGlassTargets.evaluateRiskyScopePrompt(listOf(store), removed.nextAcknowledged).shouldPrompt)
    }

    @Test
    fun preservesManualGoogleScopesEvenWhenPackageInfoIsUnavailable() {
        val obsolete = ApplicationGlassTargets.obsoleteScopedPackages(manuallyScopedGoogleApps, emptyList()) { true }
        assertTrue(obsolete.isEmpty())
    }

    @Test
    fun limitsUninstallGlassToTheExactConfirmationRoute() {
        val installer = "com.google.android.packageinstaller"
        val activity = "com.android.packageinstaller.v2.ui.UninstallLaunch"
        val delete = "android.intent.action.DELETE"
        assertTrue(ApplicationGlassTargets.isUninstallConfirmation(installer, activity, delete))
        assertTrue(ApplicationGlassTargets.isUninstallConfirmation(
            installer, activity, "android.intent.action.UNINSTALL_PACKAGE",
        ))
        assertFalse(ApplicationGlassTargets.isUninstallConfirmation("other.installer", activity, delete))
        assertFalse(ApplicationGlassTargets.isUninstallConfirmation(installer, "${activity}Other", delete))
        assertFalse(ApplicationGlassTargets.isUninstallConfirmation(installer, activity, "android.intent.action.INSTALL_PACKAGE"))
        assertFalse(ApplicationGlassTargets.isUninstallConfirmation(installer, activity, null))
    }

    @Test
    fun galleryGlassUsesTheVisibleBottomBarInsteadOfItsLayoutWrappers() {
        val plates = ApplicationGlassTargets.plates("com.sec.android.gallery3d")
        assertTrue("bottom_bar" in plates)
        assertFalse("bottom_bar_layout_container" in plates)
        assertFalse("bottom_bar_floating_container" in plates)
    }

    @Test
    fun acceptsSystemAndUpdatedSystemAppsWithCode() {
        assertTrue(ApplicationGlassTargets.includes("com.android.settings", FLAG_SYSTEM or FLAG_HAS_CODE, true))
        assertTrue(ApplicationGlassTargets.includes("com.sec.android.app.myfiles", FLAG_UPDATED_SYSTEM_APP or FLAG_HAS_CODE, true))
    }

    @Test
    fun keepsGoogleAppsHookableAndPreservesManualScopeWhileSkippingBulkSelection() {
        for (name in manuallyScopedGoogleApps) {
            for (flags in listOf(FLAG_SYSTEM or FLAG_HAS_CODE, FLAG_UPDATED_SYSTEM_APP or FLAG_HAS_CODE)) {
                assertTrue(name, ApplicationGlassTargets.includes(name, flags, true))
                assertFalse(name, ApplicationGlassTargets.includesInAutoScope(name, flags, true))
                assertFalse(name, ApplicationGlassTargets.shouldPruneScopedPackage(name, flags, true))
            }
        }
    }

    @Test
    fun includesEligibleSystemUiAppsInBulkSelection() {
        val flags = FLAG_SYSTEM or FLAG_HAS_CODE
        val updatedFlags = FLAG_UPDATED_SYSTEM_APP or FLAG_HAS_CODE
        assertTrue(ApplicationGlassTargets.includesInAutoScope("com.android.settings", flags, true))
        assertTrue(ApplicationGlassTargets.includesInAutoScope("com.android.chrome", updatedFlags, true))
        assertFalse(ApplicationGlassTargets.includesInAutoScope("com.android.settings", flags, false))
        assertFalse(ApplicationGlassTargets.includesInAutoScope("example.browser", FLAG_HAS_CODE, true))
    }

    @Test
    fun prunesDisabledPlayStoreAndHeadlessSystemDaemonsButKeepsThirdPartyApps() {
        val flags = FLAG_SYSTEM or FLAG_HAS_CODE
        assertTrue(ApplicationGlassTargets.shouldPruneScopedPackage("com.android.vending", flags, false))
        for (name in listOf("com.android.phone", "com.samsung.android.mcfds", "com.osp.app.signin")) {
            assertTrue(name, ApplicationGlassTargets.shouldPruneScopedPackage(name, flags, true))
        }
        assertFalse(ApplicationGlassTargets.shouldPruneScopedPackage("com.example.userapp", FLAG_HAS_CODE, true))
    }

    @Test
    fun keepsThirdPartyDisabledResourceOnlyAndDedicatedHostsOutOfTheCommonAdapter() {
        assertFalse(ApplicationGlassTargets.includes("example.browser", FLAG_HAS_CODE, true))
        assertFalse(ApplicationGlassTargets.includes("com.android.settings", FLAG_SYSTEM or FLAG_HAS_CODE, false))
        assertFalse(ApplicationGlassTargets.includes("com.android.overlay", FLAG_SYSTEM, true))
        for (name in GlassTargets.HOSTS + setOf("android", BuildConfig.APPLICATION_ID)) {
            assertFalse(ApplicationGlassTargets.includes(name, FLAG_SYSTEM or FLAG_HAS_CODE, true))
        }
        assertFalse(ApplicationGlassTargets.hasUiActivity("android.app.AppDetailsActivity"))
    }

    @Test
    fun keepsInputMethodAndCustomToolbarAnchorsWithinTheirSystemPackages() {
        val samsung = "com.samsung.android.honeyboard"
        assertTrue(ApplicationGlassTargets.hasInputMethodSurfaces(samsung))
        assertTrue("keyboard_background" in ApplicationGlassTargets.inputMethodPlates(samsung))
        assertTrue("clipboardPanel" in ApplicationGlassTargets.inputMethodPlates(samsung))
        assertFalse(ApplicationGlassTargets.hasInputMethodSurfaces("example.keyboard"))
        val toolbar = "org.chromium.chrome.browser.toolbar.top.ToolbarPhone"
        assertTrue(ApplicationGlassTargets.usesOverlay("com.android.chrome", toolbar))
        assertFalse(ApplicationGlassTargets.usesOverlay("example.browser", toolbar))
        assertTrue("sem_more_apps_grid_view" in ApplicationGlassTargets.plates("com.android.intentresolver"))
    }

    @Test
    fun matchesResolverTabsByLayoutAndKeepsTheAnchorPackageSpecific() {
        val tab = "resolver_profile_tab_button"
        for (resolver in listOf("com.android.intentresolver", "com.google.android.intentresolver")) {
            assertTrue(tab in ApplicationGlassTargets.layoutPlates(resolver))
            assertFalse(tab in ApplicationGlassTargets.plates(resolver))
        }
        assertFalse(tab in ApplicationGlassTargets.layoutPlates("com.android.settings"))
    }

    @Test
    fun chromeCustomTabsKeepTheirTypedBackgroundThroughAnOverlay() {
        val toolbar = "org.chromium.chrome.browser.customtabs.features.toolbar.CustomTabToolbar"
        assertTrue(ApplicationGlassTargets.usesOverlay("com.android.chrome", toolbar))
        assertFalse(ApplicationGlassTargets.usesOverlay("example.browser", toolbar))
    }

    @Test
    fun obsoleteScopedPackagesOnlyReturnsHeadlessDaemonsFromMixedScope() {
        val scoped = listOf(
            "com.android.systemui",
            "com.sec.android.app.launcher",
            "com.android.settings",
            "com.samsung.android.honeyboard",
            "com.android.phone",
            "com.samsung.android.mcfds",
            "com.osp.app.signin",
            "com.example.userapp",
        ) + manuallyScopedGoogleApps
        val desired = listOf(
            "com.android.settings",
            "com.samsung.android.honeyboard",
        )
        val obsolete = ApplicationGlassTargets.obsoleteScopedPackages(scoped, desired) { name ->
            assertFalse(name, name in GlassTargets.HOSTS)
            val flags = if (name == "com.example.userapp") FLAG_HAS_CODE else FLAG_SYSTEM or FLAG_HAS_CODE
            ApplicationGlassTargets.shouldPruneScopedPackage(name, flags, true)
        }
        assertEquals(
            listOf("com.android.phone", "com.osp.app.signin", "com.samsung.android.mcfds"),
            obsolete,
        )
    }
}
