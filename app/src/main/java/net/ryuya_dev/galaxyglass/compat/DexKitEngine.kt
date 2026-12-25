package net.ryuya_dev.galaxyglass.compat

import java.io.File
import java.lang.reflect.Modifier
import java.security.MessageDigest
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.MethodData

/** 名前・構造・文字列などの条件を照合し、候補が一意の場合だけ採用する。 */
object DexKitEngine {
    fun explore(apk: File, profiles: List<JSONObject>): Map<String, String?> {
        require(profiles.isNotEmpty())
        DexKitNative.load()
        val hash = apk.inputStream().use { stream ->
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = ByteArray(65536)
            while (true) {
                val count = stream.read(bytes)
                if (count < 0) break
                digest.update(bytes, 0, count)
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
        return DexKitBridge.create(apk.path).use { bridge ->
            bridge.setThreadNum(2)
            val merged = linkedMapOf<String, String?>()
            for (profile in profiles) {
                val resolved = resolveProfile(bridge, profile, profile.getString("sha256") == hash)
                for ((key, value) in resolved) {
                    if (key !in merged) merged[key] = value
                    else if (merged[key] != value) merged[key] = null
                }
            }
            merged
        }
    }

    private fun resolveProfile(
        bridge: DexKitBridge, profile: JSONObject, exactApk: Boolean,
    ): Map<String, String?> {
        val output = linkedMapOf<String, String?>()
        val seeds = profile.getJSONArray("classes")
        val namedClasses = if (exactApk) emptyMap() else {
            val named = (0 until seeds.length()).associate { index ->
                val name = seeds.getJSONObject(index).getString("name")
                name to bridge.getClassData(name)
            }.toMutableMap()
            for (index in 0 until seeds.length()) {
                val seed = seeds.getJSONObject(index)
                val selector = seed.optJSONObject("typeSource") ?: continue
                val owner = named[selector.getString("owner")]
                val field = owner?.fields?.singleOrNull {
                    it.name == selector.getString("field") && !Modifier.isStatic(it.modifiers)
                }
                named[seed.getString("name")] = field?.let { bridge.getClassData(it.typeName) }
            }
            named
        }
        fun namedType(type: String): String =
            if (type.endsWith("[]")) namedType(type.removeSuffix("[]")) + "[]"
            else namedClasses[type]?.name ?: type
        val exact = exactApk || (namedClasses.isNotEmpty() &&
            namedClasses.values.mapNotNull { it?.name }.toSet().size == namedClasses.size &&
            (0 until seeds.length()).all { index ->
                val seed = seeds.getJSONObject(index)
                matchesNamedClass(seed, namedClasses[seed.getString("name")], ::namedType)
            })
        val classes = linkedMapOf<String, ClassData?>()
        for (i in 0 until seeds.length()) {
            val seed = seeds.getJSONObject(i)
            val original = seed.getString("name")
            val anchors = seed.strings("anchors")
            val found =
                if (exact) namedClasses[original] ?: bridge.getClassData(original)
                else if (anchors.size >= 2) {
                    bridge.findClass { matcher { usingStrings(anchors) } }.singleOrNull()
                } else null
            classes[original] = found
            output["C:$original"] = found?.name
        }
        if (!exact) {
            // 文字列を持たないクラスは安定した名前と独立したメソッド契約が二つ以上一致する場合だけ採用する。
            repeat(3) {
                fun mappedType(type: String): String =
                    if (type.endsWith("[]")) mappedType(type.removeSuffix("[]")) + "[]"
                    else classes[type]?.name ?: type
                for (i in 0 until seeds.length()) {
                    val seed = seeds.getJSONObject(i)
                    val name = seed.getString("name")
                    if (
                        classes[name] != null ||
                            !name.startsWith("com.") ||
                            !stableName(name.substringAfterLast('.').substringBefore('$'))
                    )
                        continue
                    val candidate = bridge.getClassData(name) ?: continue
                    val methods = seed.getJSONArray("methods")
                    val contracts =
                        (0 until methods.length()).count { index ->
                            val old = methods.getJSONObject(index)
                            val methodName = old.getString("name")
                            stableName(methodName) &&
                                candidate.methods.count { actual ->
                                    actual.name == methodName &&
                                        actual.paramTypeNames ==
                                            old.strings("params").map(::mappedType) &&
                                        actual.returnTypeName ==
                                            mappedType(old.getString("returns")) &&
                                        Modifier.isStatic(actual.modifiers) ==
                                            old.getBoolean("static")
                                } == 1
                        }
                    if (contracts >= 2) {
                        classes[name] = candidate
                        output["C:$name"] = candidate.name
                    }
                }
            }
            // 内部状態クラスは検証済みの所有者と安定した親クラスの両方を条件にする。
            repeat(3) {
                for (i in 0 until seeds.length()) {
                    val seed = seeds.getJSONObject(i)
                    val name = seed.getString("name")
                    if (classes[name] != null) continue
                    val parentType = seed.optString("super")
                    if (!(parentType.startsWith("android.") || parentType.startsWith("java.")))
                        continue
                    val candidates = linkedMapOf<String, ClassData>()
                    for (j in 0 until seeds.length()) {
                        val ownerSeed = seeds.getJSONObject(j)
                        val owner = classes[ownerSeed.getString("name")] ?: continue
                        val fields = ownerSeed.getJSONArray("fields")
                        if (
                            (0 until fields.length()).none {
                                fields.getJSONObject(it).getString("type") == name
                            }
                        )
                            continue
                        for (field in owner.fields) {
                            val type = bridge.getClassData(field.typeName) ?: continue
                            if (type.superClass?.name != parentType) continue
                            val required = seed.getJSONArray("fields")
                            val sdkTypes =
                                (0 until required.length())
                                    .map { required.getJSONObject(it).getString("type") }
                                    .filter {
                                        it.startsWith("android.") || it.startsWith("java.")
                                    }
                                    .groupingBy { it }
                                    .eachCount()
                            val available =
                                type.fields.map { it.typeName }.groupingBy { it }.eachCount()
                            if (
                                sdkTypes.isNotEmpty() &&
                                    sdkTypes.all { (key, count) ->
                                        (available[key] ?: 0) >= count
                                    }
                            )
                                candidates[type.name] = type
                        }
                    }
                    val found = candidates.values.singleOrNull() ?: continue
                    classes[name] = found
                    output["C:$name"] = found.name
                }
            }
            val collisions =
                classes.entries
                    .filter { it.value != null }
                    .groupBy { it.value!!.name }
                    .values
                    .filter { it.size > 1 }
            for (group in collisions) for (entry in group) {
                classes[entry.key] = null
                output["C:${entry.key}"] = null
            }
        }
        fun mapped(type: String): String =
            if (type.endsWith("[]")) mapped(type.removeSuffix("[]")) + "[]"
            else classes[type]?.name ?: type
        val allMatched = linkedMapOf<String, MethodData>()
        for (i in 0 until seeds.length()) {
            val seed = seeds.getJSONObject(i)
            val original = seed.getString("name")
            val found = classes[original]
            val methods = seed.getJSONArray("methods")
            val matched = allMatched
            for (j in 0 until methods.length()) {
                val method = methods.getJSONObject(j)
                val key = method.getString("key")
                val params = method.strings("params").map(::mapped)
                val returns = mapped(method.getString("returns"))
                val rule = methodRule(method, exact)
                val candidates =
                    found
                        ?.methods
                        ?.filter { candidate ->
                            candidate.paramTypeNames == params &&
                                candidate.returnTypeName == returns &&
                                Modifier.isStatic(candidate.modifiers) ==
                                    method.getBoolean("static") &&
                                rule.matches(candidate.name, { candidate.usingStrings }, { opcodeHash(candidate) },
                                    { candidate.invokes.map { it.descriptor } })
                        }
                        .orEmpty()
                val candidate = candidates.singleOrNull()
                output[key] = candidate?.name
                if (candidate != null) matched[key] = candidate
            }
        }
        for (i in 0 until seeds.length()) {
            val seed = seeds.getJSONObject(i)
            val found = classes[seed.getString("name")]
            val fields = seed.getJSONArray("fields")
            for (j in 0 until fields.length()) {
                val field = fields.getJSONObject(j)
                val key = field.getString("key")
                val rule = fieldRule(field, exact)
                val type = mapped(field.getString("type"))
                val readers =
                    rule.readers.mapNotNull { allMatched[it]?.descriptor }.toSet()
                val writers =
                    rule.writers.mapNotNull { allMatched[it]?.descriptor }.toSet()
                val candidates =
                    found
                        ?.fields
                        ?.filter { candidate ->
                            candidate.typeName == type &&
                                Modifier.isStatic(candidate.modifiers) ==
                                    field.getBoolean("static") &&
                                rule.matches(candidate.name, readers, writers,
                                    { candidate.readers.map { it.descriptor } },
                                    { candidate.writers.map { it.descriptor } })
                        }
                        .orEmpty()
                output[key] = candidates.singleOrNull()?.name
            }
        }
        return output
    }

    private fun matchesNamedClass(seed: JSONObject, candidate: ClassData?, mappedType: (String) -> String): Boolean {
        if (candidate == null) return false
        val parent = candidate.superClass?.name
        if (parent != null && parent != mappedType(seed.optString("super"))) return false
        val methods = seed.getJSONArray("methods")
        val fields = seed.getJSONArray("fields")
        return (0 until methods.length()).all { index ->
            val expected = methods.getJSONObject(index)
            val parameters = expected.strings("params").map(mappedType)
            candidate.methods.count {
                it.name == expected.getString("name") && it.paramTypeNames == parameters &&
                    it.returnTypeName == mappedType(expected.getString("returns")) &&
                    Modifier.isStatic(it.modifiers) == expected.getBoolean("static")
            } == 1
        } && (0 until fields.length()).all { index ->
            val expected = fields.getJSONObject(index)
            candidate.fields.count {
                it.name == expected.getString("name") && it.typeName == mappedType(expected.getString("type")) &&
                    Modifier.isStatic(it.modifiers) == expected.getBoolean("static")
            } == 1
        }
    }

    internal data class MethodRule(
        val name: String? = null, val anchors: List<String> = emptyList(),
        val ops: String = "", val invokes: List<String> = emptyList(),
    ) {
        inline fun matches(
            candidate: String, strings: () -> Collection<String>, hash: () -> String, calls: () -> Collection<String>,
        ): Boolean = when {
            name != null -> candidate == name
            anchors.isNotEmpty() -> strings().containsAll(anchors)
            ops.isNotEmpty() && invokes.isNotEmpty() -> hash() == ops && calls().containsAll(invokes)
            else -> false
        }
    }

    internal data class FieldRule(
        val name: String? = null, val readers: List<String> = emptyList(), val writers: List<String> = emptyList(),
    ) {
        inline fun matches(
            candidate: String, requiredReaders: Set<String>, requiredWriters: Set<String>,
            reads: () -> Collection<String>, writes: () -> Collection<String>,
        ): Boolean = if (name != null) candidate == name else
            (requiredReaders.isNotEmpty() || requiredWriters.isNotEmpty()) &&
                reads().containsAll(requiredReaders) && writes().containsAll(requiredWriters)
    }

    /** 完全一致、文字列、安定名、命令列の順で選び、使用しない配列は展開しない。 */
    internal fun methodRule(method: JSONObject, exact: Boolean): MethodRule {
        val name = method.getString("name")
        if (exact) return MethodRule(name)
        val anchors = method.strings("anchors")
        if (anchors.isNotEmpty()) return MethodRule(anchors = anchors)
        if (stableName(name)) return MethodRule(name)
        return MethodRule(ops = method.getString("ops"), invokes = method.strings("invokes"))
    }

    internal fun fieldRule(field: JSONObject, exact: Boolean): FieldRule {
        val name = field.getString("name")
        if (exact || stableName(name)) return FieldRule(name)
        return FieldRule(readers = field.strings("readers"), writers = field.strings("writers"))
    }

    private val numberedName = Regex("[a-zA-Z]\\d+")

    private fun stableName(name: String): Boolean =
        name.length >= 4 && name.any { it.isLowerCase() } && !name.matches(numberedName)

    fun opcodeHash(method: MethodData): String =
        if (method.opCodes.size < 8) ""
        else GenerationStore.digest(method.opCodes.joinToString(","))

    fun JSONObject.strings(key: String): List<String> =
        getJSONArray(key).let { array -> (0 until array.length()).map { array.getString(it) } }
}
