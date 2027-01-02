package net.ryuya_dev.galaxyglass

import dev.ryuya.xposedkit.HotReloadGate
import io.github.libxposed.api.XposedInterface.Chain

/** フックと Compose の描画処理が完了した世代だけを退避する。 */
internal object GlassHookDispatch {
    @PublishedApi
    internal val gate = HotReloadGate { error ->
        HookEntry.log("GLASS_HOT_RELOAD_RETIRE_ERROR ${error.javaClass.simpleName}")
    }

    fun track() = gate.track()

    fun stop(save: () -> Unit): Boolean = gate.tryRetire(save)

    inline fun drawOrStock(stock: () -> Any?, draw: () -> Any?): Any? = gate.runOrBypass(stock, draw)

    inline fun invoke(chain: Chain, action: () -> Any?): Any? = gate.invoke(chain, action)
}
