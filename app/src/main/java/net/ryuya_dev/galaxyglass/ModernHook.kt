package net.ryuya_dev.galaxyglass

import android.util.Log
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.HookTransaction
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import net.ryuya_dev.galaxyglass.compat.compatibleDeclaredMethod
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.error.XposedFrameworkError
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicReference

/** 一部の解除に失敗しても、残りのフックは登録の逆順に解除する。 */
internal fun MutableList<ModernHook.Handle>.releaseHooks() {
    for (handle in asReversed()) {
        runCatching { handle.unhook() }.onFailure { ModernHook.log("GLASS_UNHOOK_FAILED ${it.javaClass.simpleName}") }
    }
    clear()
}

/** API 102 のフックチェーンを扱うプロジェクト共通のアダプター。 */
object ModernHook {
    @Volatile private var module: XposedModule? = null
    private val startupHandles = linkedSetOf<Handle>()
    private var starting = false
    private val activeSession = AtomicReference<AutoDeoptSession?>()

    @JvmStatic
    fun attach(value: XposedModule) {
        check(value.apiVersion >= XposedInterface.API_102) { "Xposed API 102 is required" }
        module = value
        net.ryuya_dev.galaxyglass.compat.DexKitNative.configure(value.moduleApplicationInfo)
    }

    internal fun beginDeoptSession(loader: ClassLoader, feature: String): AutoDeoptSession {
        val module = requireModule()
        val session = AutoDeoptSession(
            module = module,
            loader = loader,
            moduleInfo = module.moduleApplicationInfo,
            moduleVersion = BuildConfig.VERSION_CODE,
            feature = feature,
            logTag = "GalaxyGlassTools",
        )
        activeSession.getAndSet(session)?.retire()
        beginStartup()
        return session
    }

    internal fun retireDeoptSession() {
        activeSession.getAndSet(null)?.retire()
    }

    /** フック登録失敗は通常の例外とは異なり、フレームワーク固有の Error として届く。 */
    internal fun protectStartup(failed: (Throwable) -> Unit, action: () -> Unit) {
        try {
            BackgroundExecutors.protect(failed, action)
        } catch (error: XposedFrameworkError) {
            failed(error)
        }
    }

    internal fun beginStartup() {
        synchronized(startupHandles) { starting = true }
    }

    /** 初回設定の反映までに登録した両経路のフックを失敗時に逆順で解除する。 */
    internal fun finishStartup(success: Boolean) {
        val pending = synchronized(startupHandles) {
            starting = false
            val handles = if (success) emptyList() else startupHandles.toList().asReversed()
            startupHandles.clear()
            handles
        }
        for (handle in pending) runCatching { handle.unhook() }.onFailure {
            log("GLASS_STARTUP_UNHOOK_ERROR ${it.javaClass.simpleName}")
        }
    }

    internal fun recordHook(executable: Executable, hook: XposedInterface.HookHandle): Handle {
        val handle = object : Handle {
            private var removed = false
            override fun unhook() {
                synchronized(startupHandles) {
                    if (removed) return
                    removed = true
                    startupHandles.remove(this)
                }
                hook.unhook()
            }
        }
        synchronized(startupHandles) { if (starting) startupHandles.add(handle) }
        try {
            if (executable is Method) activeSession.get()?.record(executable)
        } catch (error: Throwable) {
            handle.unhook()
            throw error
        }
        return handle
    }

    /** 両方のフック経路で試行済みの集合を共有する。セッションがない場合だけ null を返す。 */
    internal fun deoptimizeInSession(executable: Executable): Int? =
        activeSession.get()?.deoptimizeSync(listOf(executable))

    @JvmStatic fun apiVersion(): Int = requireModule().apiVersion

    @JvmStatic
    fun frameworkDescription(): String =
        requireModule().let {
            "${it.frameworkName} ${it.frameworkVersion}"
        }

    @JvmStatic
    @Throws(ClassNotFoundException::class)
    fun findClass(name: String, loader: ClassLoader?): Class<*> =
        DexSymbols.findClass(name, false, loader)

    @JvmStatic
    fun findAndHookMethod(owner: Class<*>, name: String, vararg signature: Any?): Handle {
        val callback =
            signature.lastOrNull() as? Callback
                ?: throw IllegalArgumentException("Last argument must be a callback")
        val parameters = Array(signature.size - 1) { signature[it] as Class<*> }
        try {
            val method = owner.compatibleDeclaredMethod(name, *parameters)
            method.isAccessible = true
            return hookMethod(method, callback)
        } catch (error: NoSuchMethodException) {
            throw IllegalStateException("${owner.name}#$name signature changed", error)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun hookMethod(
        executable: Executable, callback: Callback, priority: Int = XposedInterface.PRIORITY_DEFAULT,
    ): Handle {
        val handle =
            requireModule()
                .hook(executable)
                .setPriority(priority)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    GlassHookDispatch.invoke(chain) {
                        val param = Param(chain)
                        callback.before(param)
                        param.proceed(chain)
                        callback.after(param)
                        param.resultOrThrow()
                    }
                }
        return recordHook(executable, handle)
    }

    fun interface Around {
        @Throws(Throwable::class) fun run(chain: XposedInterface.Chain): Any?
    }

    @JvmStatic
    fun aroundMethod(executable: Executable, around: Around): Handle =
        aroundMethod(executable, XposedInterface.PRIORITY_DEFAULT, around)

    @JvmStatic
    fun aroundMethod(executable: Executable, priority: Int, around: Around): Handle {
        val handle =
            requireModule()
                .hook(executable)
                .setPriority(priority)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain -> GlassHookDispatch.invoke(chain) { around.run(chain) } }
        return recordHook(executable, handle)
    }

    @JvmStatic
    fun hookAllConstructors(owner: Class<*>, callback: Callback): List<Handle> {
        val transaction = HookTransaction()
        try {
            val installed = owner.declaredConstructors.map { constructor ->
                constructor.isAccessible = true
                val handle = hookMethod(constructor, callback)
                transaction.addCleanup { handle.unhook() }
                handle
            }
            transaction.commit()
            return installed
        } catch (error: Throwable) {
            transaction.rollback()
            when (error) {
                is RuntimeException -> throw error
                is Error -> throw error
                else -> throw IllegalStateException(error)
            }
        }
    }

    @JvmStatic
    fun deoptimize(executable: Executable): Boolean {
        val count = deoptimizeInSession(executable) ?: return requireModule().deoptimize(executable)
        return count > 0
    }

    @JvmStatic
    fun log(message: String) {
        module?.log(Log.INFO, "GalaxyGlassTools", message)
    }

    fun interface Handle {
        fun unhook()
    }

    abstract class Callback {
        @Throws(Throwable::class) protected open fun beforeHookedMethod(param: Param) {}

        @Throws(Throwable::class) protected open fun afterHookedMethod(param: Param) {}

        internal fun before(param: Param) = beforeHookedMethod(param)

        internal fun after(param: Param) = afterHookedMethod(param)
    }

    class Param(chain: XposedInterface.Chain) {
        @JvmField val thisObject: Any? = chain.thisObject
        @JvmField val args: Array<Any?> = chain.args.toTypedArray()
        private var result: Any? = null
        private var throwable: Throwable? = null
        private var returnEarly = false
        private var extras: MutableMap<String, Any?>? = null

        fun hasThrowable(): Boolean = throwable != null

        fun getResult(): Any? = result

        fun setResult(value: Any?) {
            result = value
            throwable = null
            returnEarly = true
        }

        fun setObjectExtra(key: String, value: Any?) {
            val values = extras ?: mutableMapOf<String, Any?>().also { extras = it }
            values[key] = value
        }

        fun getObjectExtra(key: String): Any? = extras?.get(key)

        internal fun proceed(chain: XposedInterface.Chain) {
            if (returnEarly) return
            try {
                result = chain.proceed(args)
            } catch (error: Throwable) {
                throwable = error
            }
        }

        internal fun resultOrThrow(): Any? {
            throwable?.let { throw it }
            return result
        }
    }

    @JvmStatic
    private fun requireModule(): XposedModule =
        checkNotNull(module) { "Modern Xposed module is not attached" }
}
