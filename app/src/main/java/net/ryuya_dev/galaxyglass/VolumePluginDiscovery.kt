package net.ryuya_dev.galaxyglass

import android.content.ComponentName
import android.content.Context
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import java.lang.ref.WeakReference

internal const val SOUND_ASSISTANT = "com.samsung.android.soundassistant"

private fun Any.pluginField(name: String): Any? = runCatching {
    javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
}.getOrNull()

/** One UI の世代によっては静的な get がなく、依存先をインスタンスから取得する。 */
internal fun resolveVolumePluginManager(dependency: Class<*>, managerType: Class<*>): Any? {
    val instance = runCatching {
        dependency.getDeclaredField("sDependency").apply { isAccessible = true }.get(null)
    }.getOrNull()
    if (instance != null) {
        runCatching {
            dependency.getDeclaredMethod("getDependencyInner", Any::class.java)
                .apply { isAccessible = true }.invoke(instance, managerType)
        }.getOrNull()?.let { return it }
    }
    return runCatching {
        dependency.getDeclaredMethod("get", Class::class.java).apply { isAccessible = true }
            .invoke(null, managerType)
    }.getOrNull()
}

private fun volumePluginFromInfo(info: Any): Pair<Context, ClassLoader>? = runCatching {
    if (info.pluginField("mPackage") != SOUND_ASSISTANT) return null
    val context = info.pluginField("mPluginContext") as? Context ?: return null
    val loader = runCatching { context.classLoader }.getOrNull()
        ?: info.pluginField("mPlugin")?.javaClass?.classLoader ?: return null
    context to loader
}.getOrNull()

/** 監視開始前に読み込まれた実体を優先し、実体を取得できない場合だけキャッシュを使う。 */
internal fun findLoadedVolumePlugin(manager: Any, app: Context): Pair<Context, ClassLoader>? {
    val instances = runCatching {
        (manager.pluginField("mPluginMap") as? Map<*, *>)?.values?.toList()
    }.getOrNull().orEmpty()
    for (instance in instances) {
        val handler = instance?.pluginField("mPluginHandler") ?: continue
        // 読み込みや解除と重なる場合に備え、失敗した一覧だけを飛ばす。
        val plugins = runCatching {
            (handler.pluginField("mPlugins") as? Collection<*>)?.toList()
        }.getOrNull() ?: continue
        for (info in plugins) {
            if (info != null) volumePluginFromInfo(info)?.let { return it }
        }
    }
    return runCatching {
        val loaders = manager.pluginField("mClassLoaders") as? Map<*, *> ?: return null
        val loader = loaders[SOUND_ASSISTANT] as? ClassLoader ?: return null
        val context = checkNotNull(app.createPackageContext(SOUND_ASSISTANT, 0))
        context to loader
    }.getOrNull()
}

/** SystemUI に読み込み済みの Sound Assistant と、今後生成されるプラグインの両方を監視する。 */
internal class VolumePluginDiscovery(
    private val app: Context,
    private val loader: ClassLoader,
    previous: Any?,
) {
    private var pluginContext = WeakReference<Context>(null)
    private var pluginLoader = WeakReference<ClassLoader>(null)
    private var observer: ((Context, ClassLoader) -> Unit)? = null
    private var reportedLoaded = false

    init {
        reconnect(previous)
        runCatching { watchPluginCreation() }.onFailure {
            HookEntry.log("GLASS_VOLUME_PLUGIN_WATCH_UNAVAILABLE ${it.javaClass.simpleName}")
        }
        discoverLoadedPlugin()
    }

    private fun watchPluginCreation() {
        val manager = "com.samsung.systemui.splugins.SPluginInstanceManager"
        val wrapper = Class.forName("$manager\$PluginContextWrapper", false, loader)
        val constructor = wrapper.getDeclaredConstructor(Context::class.java, ClassLoader::class.java)
        val handler = Class.forName("$manager\$PluginHandler", false, loader)
        ModernHook.deoptimize(handler.getDeclaredMethod("handleLoadPlugin", ComponentName::class.java))
        ModernHook.aroundMethod(constructor) { chain ->
            val result = chain.proceed()
            val context = chain.getArg(0) as? Context
            val plugin = chain.getArg(1) as? ClassLoader
            if (context?.packageName == SOUND_ASSISTANT && plugin != null) {
                register(context, plugin)
            }
            result
        }
    }

    @Synchronized
    fun stateForReload(): Array<Any> = arrayOf(pluginContext, pluginLoader)

    private fun reconnect(saved: Any?) {
        val state = saved as? Array<*> ?: return
        val context = (state.getOrNull(0) as? WeakReference<*>)?.get() as? Context ?: return
        val loader = (state.getOrNull(1) as? WeakReference<*>)?.get() as? ClassLoader ?: return
        register(context, loader)
    }

    @Synchronized
    private fun hasPlugin() = pluginContext.get() != null && pluginLoader.get() != null

    private fun discoverLoadedPlugin() {
        if (hasPlugin()) return
        // プラグイン生成時のフックと相互に待たないよう、SystemUI の探索中はロックを保持しない。
        val (context, plugin) = runCatching {
            val dependency = DexSymbols.findClass("com.android.systemui.Dependency", false, loader)
            val type = Class.forName("com.samsung.systemui.splugins.SPluginManager", false, loader)
            val manager = resolveVolumePluginManager(dependency, type) ?: return
            findLoadedVolumePlugin(manager, app)
        }.getOrNull() ?: return
        synchronized(this) {
            // 探索中に生成された新しいプラグインを古い情報で上書きしない。
            if (hasPlugin()) return
            register(context, plugin)
            if (!reportedLoaded) {
                reportedLoaded = true
                HookEntry.log("GLASS_VOLUME_PLUGIN_DISCOVERED_LOADED")
            }
        }
    }

    @Synchronized
    fun close() { observer = null }

    fun observe(listener: (Context, ClassLoader) -> Unit) {
        synchronized(this) {
            observer = listener
            val context = pluginContext.get()
            val loader = pluginLoader.get()
            if (context != null && loader != null) {
                listener(context, loader)
                return
            }
            // 弱参照の片方だけが残っていても、この監視先には再取得した組を通知する。
            pluginLoader = WeakReference(null)
        }
        discoverLoadedPlugin()
    }

    @Synchronized
    private fun register(context: Context, loader: ClassLoader) {
        pluginContext = WeakReference(context)
        // 同じローダーのフックは、パッケージの Context が回収された後も有効。
        if (pluginLoader.get() === loader) return
        pluginLoader = WeakReference(loader)
        observer?.invoke(context, loader)
    }
}
