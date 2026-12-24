package net.ryuya_dev.galaxyglass

import android.content.SharedPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class GlassSettingsTest {
    private fun preferences(vararg entries: Pair<String, Boolean>): SharedPreferences {
        val values = mapOf(*entries)
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            check(method.name == "getBoolean")
            val (key, defaultValue) = requireNotNull(args)
            values[key as String] ?: defaultValue
        } as SharedPreferences
    }

    @Test
    fun unsetLockScreenInheritsEnabledSystemSurfaces() {
        val prefs = preferences(GlassAppearance.SYSTEM_SURFACES to true)
        assertTrue(GlassSettings.resolveHomeSetting(prefs, GlassAppearance.LOCK_SCREEN))
    }

    @Test
    fun explicitLockScreenOffOverridesEnabledSystemSurfaces() {
        val prefs = preferences(GlassAppearance.SYSTEM_SURFACES to true, GlassAppearance.LOCK_SCREEN to false)
        assertFalse(GlassSettings.resolveHomeSetting(prefs, GlassAppearance.LOCK_SCREEN))
    }

    @Test
    fun explicitLockScreenOnOverridesDisabledSystemSurfaces() {
        val prefs = preferences(GlassAppearance.SYSTEM_SURFACES to false, GlassAppearance.LOCK_SCREEN to true)
        assertTrue(GlassSettings.resolveHomeSetting(prefs, GlassAppearance.LOCK_SCREEN))
    }

    @Test
    fun lockScreenDefaultsToOffWhenBothKeysAreAbsent() {
        assertFalse(GlassSettings.resolveHomeSetting(preferences(), GlassAppearance.LOCK_SCREEN))
    }

    @Test
    fun otherKeysUseTheirOwnValuesAndDefaultToOff() {
        val prefs = preferences(GlassAppearance.SYSTEM_SURFACES to true, GlassAppearance.HOME to true)
        assertFalse(GlassSettings.resolveHomeSetting(prefs, GlassAppearance.QUICK))
        assertFalse(GlassSettings.resolveHomeSetting(prefs, GlassAppearance.NOTIFICATIONS))
        assertTrue(GlassSettings.resolveHomeSetting(prefs, GlassAppearance.HOME))
    }
}
