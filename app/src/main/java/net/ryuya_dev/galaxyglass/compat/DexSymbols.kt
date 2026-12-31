package net.ryuya_dev.galaxyglass.compat

import net.ryuya_dev.galaxyglass.BuildConfig
import net.ryuya_dev.galaxyglass.BackgroundExecutors
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import net.ryuya_dev.galaxyglass.GlassTargets
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.WeakHashMap

/** フック内では APK ごとの検証結果をキャッシュから参照し、DexKit や Binder を呼び出さない。 */
object DexSymbols {
    private data class Group(
        val paths: List<String>,
        val bindings: Map<String, String?>,
        val ambiguous: Boolean = false,
        val reviewedStock: Boolean = false,
    ) {
        val classes =
            bindings.entries
                .filter { it.key.startsWith("C:") && it.value != null }
                .associate { it.value!! to it.key.removePrefix("C:") }
        val invocations =
            bindings.entries
                .filter { it.key.startsWith("M:") }
                .groupBy { entry ->
                    val key = entry.key
                    val params = key.substringAfter('(').removeSuffix(")")
                    key.substringBefore('(') +
                        "#" +
                        if (params.isEmpty()) 0 else params.count { it == ',' } + 1
                }
                .mapValues { (_, entries) -> entries.map { it.value }.distinct() }
        val members =
            buildMap<String, String> {
                for ((key, value) in bindings) {
                    if (value == null || (!key.startsWith("M:") && !key.startsWith("F:"))) continue
                    val owner = key.substring(2).substringBefore('#')
                    val actualOwner = bindings["C:$owner"] ?: owner
                    val legacy = key.substringAfter('#').substringBefore('(')
                    val suffix = if (key.startsWith("M:")) "(" + key.substringAfter('(') else ""
                    val actualKey = key.take(2) + actualOwner + "#" + value + suffix
                    val old = get(actualKey)
                    put(actualKey, if (old != null && old != legacy) "!ambiguous" else legacy)
                }
            }
    }

    private data class Snapshot(val epoch: Long, val groups: List<Group>)

    @Volatile private var snapshot = Snapshot(0, emptyList())
    @Volatile private var configured = false
    @Volatile private var prepared = false
    @Volatile private var reviewedHost = false
    private val worker = BackgroundExecutors.serial("GlassDexSymbols", daemon = true)
    private val waiting = mutableListOf<() -> Unit>()
    private var attachedObserver: Pair<Context, ContentObserver>? = null

    fun detachObserver() {
        attachedObserver?.let { (context, observer) ->
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
        attachedObserver = null
    }

    fun cancelPendingPreparation() {
        detachObserver()
        synchronized(waiting) { waiting.clear() }
        worker.shutdownNow()
        DexRuntimeCache.retire()
    }

    /** 未検証のホストではメインスレッドを塞がずに検証結果を待つ。 */
    fun whenPrepared(context: Context, action: () -> Unit) {
        configure(context)
        if (context.packageName !in DexKitConfig.HOSTS) {
            action()
            return
        }
        synchronized(waiting) {
            if (!prepared && !reviewedHost) {
                waiting += action
                return
            }
        }
        action()
    }

    /** 探索結果が必要な機能は、検証済みのホストでも探索完了を待つ。 */
    fun whenDiscovered(context: Context, action: () -> Unit) {
        configure(context)
        synchronized(waiting) {
            if (!prepared) {
                waiting += action
                return
            }
        }
        action()
    }

    fun canInstallNow(context: Context): Boolean {
        configure(context)
        return prepared || reviewedHost
    }

    /** 記録済みの契約がすべて成立するときに限り、バージョンの完全一致条件を解除する。 */
    fun provenTarget(loader: ClassLoader?): Boolean {
        if (!prepared) return false
        val data = group(loader)?.bindings ?: return false
        // かこって検索の任意プラグインは専用コントローラーで解決する。
        val required = data.filterKeys { it != "C:circle.recents.TaskSource" }
        return required.isNotEmpty() && required.values.all { it != null }
    }

    private val owners = WeakHashMap<ClassLoader, Pair<Long, Group?>>()

    internal fun isReviewedStock(loader: ClassLoader?): Boolean = group(loader)?.reviewedStock == true

    /** ホームの難読化名は、検証済みの One UI 9 以降の標準 APK に限って使用する。 */
    internal fun isReviewedStockApk(pkg: String, version: Long, paths: List<String>, sdk: Int): Boolean =
        version in DexKitConfig.KNOWN_VERSIONS[pkg].orEmpty() && when (pkg) {
            GlassTargets.LAUNCHER -> sdk >= 37 &&
                paths == listOf("/system/priv-app/TouchWizHome_2017/TouchWizHome_2017.apk")
            GlassTargets.SYSTEM_UI -> GlassTargets.supportsSystemGlass(sdk) &&
                (paths == listOf("/system_ext/priv-app/SystemUI/SystemUI.apk") ||
                    paths == listOf("/system/system_ext/priv-app/SystemUI/SystemUI.apk") ||
                    paths == listOf("/system/priv-app/SystemUI/SystemUI.apk"))
            else -> false
        }

    fun configure(context: Context) {
        if (
            configured ||
                (context.packageName != DexKitConfig.MODULE_ID &&
                    context.packageName !in DexKitConfig.HOSTS)
        )
            return
        configured = true
        DexRuntimeCache.configure(context)
        // 検証済みの標準 APK は準備中も従来通り起動し、それ以外は探索結果を待つ。
        val initial = mutableListOf<Group>()
        val reviewedStock = mutableSetOf<List<String>>()
        for (pkg in DexKitConfig.KNOWN_VERSIONS.keys) {
            try {
                val info = context.packageManager.getApplicationInfo(pkg, 0)
                val version = context.packageManager.getPackageInfo(pkg, 0).longVersionCode
                val paths = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
                val stock = isReviewedStockApk(pkg, version, paths, Build.VERSION.SDK_INT)
                if (stock) reviewedStock += paths
                if (pkg == context.packageName) reviewedHost = stock
                val bindings =
                    if (stock) emptyMap()
                    else DexKitConfig.CLASSES_BY_TARGET[pkg].orEmpty().associate { "C:$it" to null }
                initial += Group(paths, bindings, reviewedStock = stock)
            } catch (_: Exception) {
                // 任意のパッケージを取得できない場合は次の対象へ進む。
            }
        }
        snapshot = Snapshot(snapshot.epoch + 1, initial)
        val uri = Uri.parse("content://${DexKitConfig.MODULE_ID}.dexkit/ready")
        val main = Handler(Looper.getMainLooper())
        var reading = false
        var changed = false
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                if (attachedObserver?.second !== this) return
                if (reading) {
                    changed = true
                    return
                }
                reading = true
                worker.execute {
                    var groups: List<Group>? = null
                    BackgroundExecutors.protect({ error ->
                        android.util.Log.w("GalaxyGlassTools", "DEX_BINDINGS_FAILED ${error.javaClass.simpleName}")
                    }) {
                        groups = readGroups(context, uri, reviewedStock)
                    }
                    val resolved = groups
                    main.post {
                        // 退避後の旧世代からフックを登録しない。
                        if (attachedObserver?.second !== this) return@post
                        reading = false
                        if (resolved == null) {
                            if (changed) {
                                changed = false
                                onChange(false)
                            }
                            return@post
                        }
                        snapshot = Snapshot(snapshot.epoch + 1, resolved)
                        val actions = synchronized(waiting) {
                            prepared = true
                            waiting.toList().also { waiting.clear() }
                        }
                        detachObserver()
                        actions.forEach { it() }
                    }
                }
            }
        }
        // 初回取得より先に監視を開始し、取得と登録の間の完了通知を失わないようにする。
        context.contentResolver.registerContentObserver(uri, false, observer)
        attachedObserver = context to observer
        observer.onChange(false)
    }

    private fun readGroups(context: Context, uri: Uri, reviewedStock: Set<List<String>>): List<Group>? {
        val result = DexRuntimeCache.callUnstableProvider(context, uri, "bindings", context.packageName, null)
        if (result?.getInt("moduleVersion") != BuildConfig.VERSION_CODE || !result.getBoolean("ready")) return null
        val raw = GenerationStore.decode(result.getByteArray("snapshot") ?: return null).bindings
        val packages = linkedMapOf<String, MutableMap<String, String?>>()
        for ((key, value) in raw) {
            packages.getOrPut(key.substringBefore('|')) { linkedMapOf() }[key.substringAfter('|')] = value
        }
        return packages.values.map { values ->
            val paths = DexRuntimeCache.list(values, "paths")
            // 検証済み標準 APK の契約は探索結果の欠落で上書きしない。
            if (paths in reviewedStock) Group(paths, emptyMap(), reviewedStock = true)
            else Group(paths, values.filterKeys {
                it.startsWith("C:") || it.startsWith("M:") || it.startsWith("F:")
            })
        }
    }

    private fun group(loader: ClassLoader?): Group? {
        if (loader == null) return null
        val current = snapshot
        synchronized(owners) {
            owners[loader]
                ?.takeIf { it.first == current.epoch }
                ?.let {
                    check(it.second?.ambiguous != true) { "Ambiguous APK classloader" }
                    return it.second
                }
        }
        val text = loader.toString()
        val matches = current.groups.filter { it.paths.any { path -> text.contains(path) } }
        // 別プラグインの同名クラスや、所属先が曖昧なローダーを使用しない。
        val found =
            if (matches.size > 1) Group(emptyList(), emptyMap(), ambiguous = true) else matches.singleOrNull()
        synchronized(owners) { owners[loader] = current.epoch to found }
        check(found?.ambiguous != true) { "Ambiguous APK classloader" }
        return found
    }

    private val packageSegment = Regex("[a-z][a-z0-9_]+")
    private val numberedClass = Regex("[a-zA-Z]\\d+")

    /** 難読化名や匿名・合成クラスは、同名の別クラスと衝突し得るため除外する。 */
    internal fun isStableClassName(name: String): Boolean {
        val parts = name.split('.')
        if (parts.size < 3 || parts.dropLast(1).any { !packageSegment.matches(it) }) return false
        return parts.last().split('$').all { part ->
            part.length >= 4 && part.first().isLetter() && part.any { it in 'a'..'z' } &&
                !numberedClass.matches(part) && "ExternalSynthetic" !in part
        }
    }

    fun findClass(name: String?, initialize: Boolean, loader: ClassLoader?): Class<*> {
        if (name == null) throw NullPointerException("name")
        if (name.startsWith("[")) {
            var dimensions = 0
            while (name.getOrNull(dimensions) == '[') dimensions++
            if (name.getOrNull(dimensions) == 'L' && name.endsWith(';')) {
                val component =
                    findClass(name.substring(dimensions + 1, name.length - 1), false, loader)
                return java.lang.reflect.Array.newInstance(component, *IntArray(dimensions))
                    .javaClass
            }
        }
        val existing =
            try {
                Class.forName(name, false, loader)
            } catch (_: ClassNotFoundException) {
                null
            }
        val requested = group(loader)
        val source =
            if (requested?.bindings?.containsKey("C:$name") == true) requested
            else existing?.let { group(it.classLoader) } ?: requested
        if (source != null) {
            val key = "C:$name"
            if (source.bindings.containsKey(key)) {
                val actual = source.bindings[key]
                if (actual == null) {
                    // 検索完了後に限り、安定した元の名前で取得し、各機能の契約検証に委ねる。
                    if (prepared && existing != null && isStableClassName(name)) {
                        return if (initialize) Class.forName(name, true, loader) else existing
                    }
                    throw ClassNotFoundException("Unproven updated class: $name")
                }
                val resolved = Class.forName(actual, false, loader)
                // 改名後のクラスが親ローダーの別 APK と衝突するのを防ぐ。
                // 同名の共有依存クラスでは通常の親ローダーへの委譲を維持する。
                if (actual != name && group(resolved.classLoader) !== source) {
                    throw ClassNotFoundException("Updated class belongs to another APK: $name")
                }
                return if (initialize) Class.forName(actual, true, loader) else resolved
            }
        }
        if (existing != null) return if (initialize) Class.forName(name, true, loader) else existing
        val candidates =
            snapshot.groups
                .mapNotNull { candidate ->
                    val actual = candidate.bindings["C:$name"] ?: return@mapNotNull null
                    val type =
                        try {
                            Class.forName(actual, false, loader)
                        } catch (_: ClassNotFoundException) {
                            return@mapNotNull null
                        }
                    if (group(type.classLoader) !== candidate) null else type
                }
                .distinct()
        val type =
            candidates.singleOrNull()
                ?: throw ClassNotFoundException("Missing or ambiguous updated class: $name")
        return if (initialize) Class.forName(type.name, true, loader) else type
    }

    fun findClass(name: String?): Class<*> =
        findClass(name, true, DexSymbols::class.java.classLoader)

    fun findClass(name: String?, loader: ClassLoader?): Class<*> = findClass(name, false, loader)

    fun logicalName(type: Class<*>): String {
        if (!type.isArray) return group(type.classLoader)?.classes?.get(type.name) ?: type.name
        var component = type
        var dimensions = 0
        while (component.isArray) {
            dimensions++
            component = component.componentType!!
        }
        return if (component.isPrimitive) type.name
        else "[".repeat(dimensions) + "L" + logicalName(component) + ";"
    }

    private fun symbolType(type: Class<*>): String =
        if (type.isArray) symbolType(type.componentType!!) + "[]" else logicalName(type)

    private fun methodKey(owner: Class<*>, name: String, params: Array<out Class<*>?>): String =
        "M:${logicalName(owner)}#$name(${params.joinToString(",") { symbolType(it ?: throw NullPointerException("parameter type")) }})"

    private fun methodName(owner: Class<*>, name: String, params: Array<out Class<*>?>): String {
        val data = group(owner.classLoader)?.bindings ?: return name
        val key = methodKey(owner, name, params)
        return if (data.containsKey(key))
            data[key] ?: throw NoSuchMethodException("Unproven updated method: $key")
        else name
    }

    fun declaredMethod(owner: Class<*>, name: String?, vararg params: Class<*>?): Method =
        if (name == null) throw NullPointerException("name")
        else if (params.any { it == null }) owner.getDeclaredMethod(name, *params)
        else owner.getDeclaredMethod(methodName(owner, name, params), *params)

    fun publicMethod(owner: Class<*>, name: String?, vararg params: Class<*>?): Method {
        if (name == null) throw NullPointerException("name")
        if (params.any { it == null }) return owner.getMethod(name, *params)
        val visited = mutableSetOf<Class<*>>()
        val pending = java.util.ArrayDeque<Class<*>>()
        pending.add(owner)
        while (pending.isNotEmpty()) {
            val type = pending.removeFirst()
            if (!visited.add(type)) continue
            val actual = methodName(type, name, params)
            if (actual != name) return owner.getMethod(actual, *params)
            type.superclass?.let(pending::add)
            type.interfaces.forEach(pending::add)
        }
        return owner.getMethod(name, *params)
    }

    private fun fieldName(owner: Class<*>, name: String): String {
        val data = group(owner.classLoader)?.bindings ?: return name
        val key = "F:${logicalName(owner)}#$name"
        return if (data.containsKey(key))
            data[key] ?: throw NoSuchFieldException("Unproven updated field: $key")
        else name
    }

    fun declaredField(owner: Class<*>, name: String?): Field =
        if (name == null) throw NullPointerException("name")
        else owner.getDeclaredField(fieldName(owner, name))

    fun publicField(owner: Class<*>, name: String?): Field {
        if (name == null) throw NullPointerException("name")
        val visited = mutableSetOf<Class<*>>()
        fun translated(type: Class<*>): String? {
            if (!visited.add(type)) return null
            val actual = fieldName(type, name)
            if (actual != name) return actual
            for (contract in type.interfaces) translated(contract)?.let {
                return it
            }
            return type.superclass?.let(::translated)
        }
        translated(owner)?.let {
            return owner.getField(it)
        }
        return owner.getField(name)
    }

    /** 検証済みの名前に変換した後のオーバーロードとボックス化の解決は呼び出し側に委ねる。 */
    fun invocationName(owner: Class<*>, name: String, parameterCount: Int): String {
        var current: Class<*>? = owner
        while (current != null) {
            val group = group(current.classLoader)
            val names = group?.invocations?.get("M:${logicalName(current)}#$name#$parameterCount")
            if (names != null) {
                check(names.size == 1 && names.single() != null) {
                    "Unproven or ambiguous invocation"
                }
                return names.single()!!
            }
            current = current.superclass
        }
        return name
    }

    fun memberName(member: Member): String {
        val data = group(member.declaringClass.classLoader) ?: return member.name
        val prefix = if (member is Method) "M:" else "F:"
        val suffix =
            if (member is Method) "(${member.parameterTypes.joinToString(",") { symbolType(it) }})"
            else ""
        val legacy = data.members[prefix + member.declaringClass.name + "#" + member.name + suffix]
        check(legacy != "!ambiguous") { "Ambiguous updated member" }
        if (legacy != null) return legacy
        val key = prefix + logicalName(member.declaringClass) + "#" + member.name + suffix
        check(!data.bindings.containsKey(key) || data.bindings[key] != null) {
            "Unproven updated member"
        }
        return member.name
    }
}

fun Class<*>.compatibleDeclaredMethod(name: String?, vararg params: Class<*>?): Method =
    DexSymbols.declaredMethod(this, name, *params)

fun Class<*>.compatibleMethod(name: String?, vararg params: Class<*>?): Method =
    DexSymbols.publicMethod(this, name, *params)

fun Class<*>.compatibleDeclaredField(name: String?): Field = DexSymbols.declaredField(this, name)

fun Class<*>.compatibleField(name: String?): Field = DexSymbols.publicField(this, name)

fun ClassLoader.compatibleClass(name: String?): Class<*> = DexSymbols.findClass(name, false, this)

fun Class<*>.compatibleName(): String = DexSymbols.logicalName(this)

fun File.compatibleName(): String = name

fun java.lang.Thread.compatibleName(): String = name

fun java.lang.Package.compatibleName(): String = name

fun Member.compatibleName(): String = DexSymbols.memberName(this)
