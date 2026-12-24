package net.ryuya_dev.galaxyglass.hook

import dev.ryuya.xposedkit.HookTransaction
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
    ): MutableSet<HookCallback.Unhook> =
        hookAll(type.declaredMethods.asSequence().filter { it.compatibleName() == name }, callback)

    @JvmStatic
    fun hookAllConstructors(
        type: Class<*>,
        callback: HookCallback,
    ): MutableSet<HookCallback.Unhook> = hookAll(type.declaredConstructors.asSequence(), callback)

    private fun hookAll(
        members: Sequence<Executable>,
        callback: HookCallback,
    ): MutableSet<HookCallback.Unhook> {
        val transaction = HookTransaction()
        try {
            val installed = members.mapTo(linkedSetOf()) { member ->
                val handle = hook(member, callback)
                transaction.addCleanup { handle.unhook() }
                handle
            }
            transaction.commit()
            return installed
        } catch (error: Throwable) {
            transaction.rollback()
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
