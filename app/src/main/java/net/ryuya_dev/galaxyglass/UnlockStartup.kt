package net.ryuya_dev.galaxyglass

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** 登録中のロック解除も含め、解除通知とキャンセルのいずれかを一度だけ処理する。 */
internal class UnlockStartup(
    private val isUnlocked: () -> Boolean,
    private val subscribe: (() -> Unit) -> (() -> Unit),
) {
    fun run(ready: () -> Unit): () -> Unit {
        if (isUnlocked()) {
            ready()
            return {}
        }
        val completed = AtomicBoolean()
        val unsubscribe = AtomicReference<(() -> Unit)?>(null)
        fun dispose() {
            unsubscribe.getAndSet(null)?.invoke()
        }
        fun check() {
            if (!completed.get() && isUnlocked() && completed.compareAndSet(false, true)) {
                dispose()
                ready()
            }
        }
        unsubscribe.set(subscribe(::check))
        // 登録中の同期通知と、初回判定から登録までの間に通知を受けず解除された場合の両方に対応する。
        if (completed.get()) dispose() else check()
        return {
            if (completed.compareAndSet(false, true)) dispose()
        }
    }
}
