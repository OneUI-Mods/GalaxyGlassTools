package net.ryuya_dev.galaxyglass.hook

import net.ryuya_dev.galaxyglass.GlassHookDispatch
import net.ryuya_dev.galaxyglass.ModernHook
import net.ryuya_dev.galaxyglass.compat.compatibleName
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.util.concurrent.atomic.AtomicLong

/** 現在接続している API 102 のフレームワークにフックを登録する。 */
object Hooks {
    @Volatile private var framework: XposedInterface? = null
    private val ids = AtomicLong()

    @JvmStatic
    fun attach(api: XposedInterface) {
        check(api.apiVersion >= 102) { "libxposed API 102 required" }
        framework = api
        api.log(4, "GalaxyModule", "libxposed API 102 attached")
    }

    @kotlin.jvm.JvmStatic
    private fun api(): XposedInterface =
        checkNotNull(framework) { "Modern hook framework not attached" }

    @JvmStatic
    fun hook(method: Executable, callback: HookCallback): HookCallback.Unhook =
        HookCallback.Unhook(
            api()
                .hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .setId("galaxy-${ids.incrementAndGet()}")
                .intercept { chain -> GlassHookDispatch.invoke(chain) { callback.intercept(chain) } }
        ).also { ModernHook.recordHook(method) }

    @JvmStatic
    fun hookAllMethods(
        type: Class<*>,
        name: String?,
        callback: HookCallback,
    ): MutableSet<HookCallback.Unhook> {
        val installed = linkedSetOf<HookCallback.Unhook>()
        try {
            for (method in type.declaredMethods) if (method.compatibleName() == name)
                installed += hook(method, callback)
            return installed
        } catch (error: Throwable) {
            installed.forEach { it.unhook() }
            throw error
        }
    }

    @JvmStatic
    fun hookAllConstructors(
        type: Class<*>,
        callback: HookCallback,
    ): MutableSet<HookCallback.Unhook> {
        val installed = linkedSetOf<HookCallback.Unhook>()
        try {
            for (constructor in type.declaredConstructors) installed += hook(constructor, callback)
            return installed
        } catch (error: Throwable) {
            installed.forEach { it.unhook() }
            throw error
        }
    }

    @JvmStatic
    fun deoptimize(method: Executable) {
        // 既に試行したメソッドでも成功件数は 0 になるため、再試行や例外送出は行わない。
        if (ModernHook.deoptimizeInSession(method) != null) return
        check(api().deoptimize(method)) { "Could not deoptimize $method" }
    }

    @JvmStatic
    fun log(message: String) {
        framework?.log(4, "GalaxyModule", message)
    }

    @JvmStatic
    fun log(error: Throwable) {
        framework?.log(6, "GalaxyModule", error.toString(), error)
    }
}
