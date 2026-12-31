package net.ryuya_dev.galaxyglass

import android.content.SharedPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

class GlassSettingsTest {
    @Test
    fun previewOnlyNoticeIsDeviceIndependentInEveryLocale() {
        val locales = listOf("", "-ja", "-ko", "-zh-rCN", "-zh-rTW", "-ru", "-pt-rBR", "-in", "-tr", "-es")
        for (suffix in locales) {
            val file = File("src/main/res/values$suffix/strings_glass.xml")
            val xml = file.readText()
            val text = Regex("""<string name="glass_preview_only">([^<]+)</string>""")
                .findAll(xml).single().groupValues[1]
            assertTrue(file.path, text.isNotBlank())
            assertFalse(file.path, Regex("SM-|BZI9|One UI [0-9]").containsMatchIn(text))
        }
    }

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
    fun migrationPreservesAbsentLockScreenAndExplicitFalse() {
        val lock = GlassAppearance.LOCK_SCREEN
        val system = GlassAppearance.SYSTEM_SURFACES
        fun migrate(incoming: Map<String, Boolean>, saved: Map<String, Boolean> = emptyMap()): Boolean {
            val merged = saved.toMutableMap()
            for (key in GlassSettings.homeKeys) {
                if (GlassSettings.shouldImportSetting(merged.containsKey(key), incoming.containsKey(key))) {
                    merged[key] = incoming.getValue(key)
                }
            }
            return GlassSettings.resolveHomeSetting(preferences(*merged.toList().toTypedArray()), lock)
        }
        assertTrue(migrate(mapOf(system to true)))
        assertFalse(migrate(mapOf(system to true, lock to false)))
        assertTrue(migrate(mapOf(lock to false), mapOf(lock to true)))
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
