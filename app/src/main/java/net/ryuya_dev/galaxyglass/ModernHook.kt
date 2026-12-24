package net.ryuya_dev.galaxyglass

import android.util.Log
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.HookTransaction
import net.ryuya_dev.galaxyglass.compat.DexSymbols
import net.ryuya_dev.galaxyglass.compat.compatibleDeclaredMethod
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicReference

/** API 102 のフックチェーンを扱うプロジェクト共通のアダプター。 */
object ModernHook {
    @Volatile private var module: XposedModule? = null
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
        return session
    }

    internal fun retireDeoptSession() {
        activeSession.getAndSet(null)?.retire()
    }

    internal fun recordHook(executable: Executable) {
        if (executable is Method) activeSession.get()?.record(executable)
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
        recordHook(executable)
        return Handle { handle.unhook() }
    }

    fun interface Around {
        @Throws(Throwable::class) fun run(chain: XposedInterface.Chain): Any?
    }

    @JvmStatic
    fun aroundMethod(executable: Executable, around: Around): Handle {
        val handle =
            requireModule()
                .hook(executable)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain -> GlassHookDispatch.invoke(chain) { around.run(chain) } }
        recordHook(executable)
        return Handle { handle.unhook() }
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
        private val extras = mutableMapOf<String, Any?>()

        fun hasThrowable(): Boolean = throwable != null

        fun getResult(): Any? = result

        fun setResult(value: Any?) {
            result = value
            throwable = null
            returnEarly = true
        }

        fun setObjectExtra(key: String, value: Any?) {
            extras[key] = value
        }

        fun getObjectExtra(key: String): Any? = extras[key]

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
