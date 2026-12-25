package net.ryuya_dev.galaxyglass.compat

import java.io.File
import java.util.zip.GZIPInputStream
import net.ryuya_dev.galaxyglass.compat.DexKitEngine.strings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DexProfileNormalizationTest {
    private val asset = listOf("src/main/assets", "app/src/main/assets")
        .map { File(it, "oneui-dexkit-profiles.json") }.first { it.isFile }

    @Test
    fun normalizedAssetMatchesGenerationHash() {
        assertEquals(DexKitConfig.PROFILE_HASH, GenerationStore.digest(asset.readText()))
    }

    private fun stable(name: String) = name.length >= 4 && name.any(Char::isLowerCase) &&
        !name.matches(Regex("[a-zA-Z]\\d+"))

    private fun JSONObject.compareEntries(
        other: JSONObject, key: String, compare: (JSONObject, JSONObject) -> Unit,
    ) {
        val original = getJSONArray(key)
        val normalized = other.getJSONArray(key)
        assertEquals(original.length(), normalized.length())
        for (index in 0 until original.length()) {
            compare(original.getJSONObject(index), normalized.getJSONObject(index))
        }
    }

    @Test
    fun everyProfilePreservesAllMatchingRulesAndStructuralInputs() {
        val stream = checkNotNull(javaClass.getResourceAsStream("/oneui-dexkit-profiles-original.json.gz"))
        val raw = GZIPInputStream(stream).bufferedReader().use { it.readText() }
        assertEquals("9623434df7ccca227dd35351ad6ff1ba6fa7a4f8f4057a2b64de900fbbf16e30",
            GenerationStore.digest(raw))
        val original = JSONObject(raw)
        val normalized = JSONObject(asset.readText())
        // 候補 APK の内容に依存しない照合条件全体を完全一致・構造照合の両経路で比較する。
        original.compareEntries(normalized, "profiles") { profile, current ->
            profile.compareEntries(current, "classes") { owner, actual ->
                owner.compareEntries(actual, "methods") { before, after ->
                    for (exact in listOf(true, false)) {
                        val originalRule = DexKitEngine.methodRule(before, exact)
                        val rule = DexKitEngine.methodRule(after, exact)
                        assertEquals(before.getString("key"), originalRule, rule)
                        val name = before.getString("name")
                        val anchors = before.strings("anchors")
                        val ops = before.getString("ops")
                        val invokes = before.strings("invokes")
                        for (candidate in listOf(name, "renamed")) {
                            for (present in listOf(true, false)) {
                                val expected = when {
                                    exact -> name == candidate
                                    anchors.isNotEmpty() -> present
                                    stable(name) -> name == candidate
                                    else -> present && ops.isNotEmpty() && invokes.isNotEmpty()
                                }
                                val matched = rule.matches(candidate,
                                    { if (present) anchors else emptyList() }, { if (present) ops else "" },
                                    { if (present) invokes else emptyList() })
                                assertEquals(before.getString("key"), expected, matched)
                            }
                        }
                    }
                    if (before.getJSONArray("anchors").length() > 0 || stable(before.getString("name"))) {
                        before.put("ops", "").put("invokes", JSONArray())
                    }
                }
                owner.compareEntries(actual, "fields") { before, after ->
                    for (exact in listOf(true, false)) {
                        val rule = DexKitEngine.fieldRule(after, exact)
                        assertEquals(before.getString("key"), DexKitEngine.fieldRule(before, exact), rule)
                        val name = before.getString("name")
                        val readers = before.strings("readers")
                        val writers = before.strings("writers")
                        for (candidate in listOf(name, "renamed")) {
                            for (present in listOf(true, false)) {
                                val expected = if (exact || stable(name)) candidate == name
                                    else present && (readers.isNotEmpty() || writers.isNotEmpty())
                                val matched = rule.matches(candidate, rule.readers.toSet(), rule.writers.toSet(),
                                    { if (present) readers else emptyList() },
                                    { if (present) writers else emptyList() })
                                assertEquals(before.getString("key"), expected, matched)
                            }
                        }
                    }
                    if (stable(before.getString("name"))) {
                        before.put("readers", JSONArray()).put("writers", JSONArray())
                    }
                }
            }
        }
        // クラス・型・引数・戻り値・キー・順序など、正規化対象外の全入力も一致させる。
        assertEquals(toCanonicalValue(original), toCanonicalValue(normalized))
    }

    /** Android SDK の org.json には similar() が無いため、構造比較用の標準コレクションへ変換する。 */
    private fun toCanonicalValue(value: Any?): Any? = when (value) {
        is JSONObject -> buildMap {
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                put(key, toCanonicalValue(value.get(key)))
            }
        }
        is JSONArray -> List(value.length()) { index -> toCanonicalValue(value.get(index)) }
        else -> value
    }
}
