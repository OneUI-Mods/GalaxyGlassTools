package net.ryuya_dev.galaxyglass

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** メインスレッド外で直列処理し、待機が続くとスレッドを解放する。 */
internal object BackgroundExecutors {
    /** 復旧可能な例外とネイティブライブラリの読み込み失敗を実行境界で扱う。 */
    inline fun protect(onFailure: (Throwable) -> Unit, action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            onFailure(error)
        } catch (error: LinkageError) {
            onFailure(error)
        }
    }

    fun serial(
        name: String,
        daemon: Boolean = false,
        idleMillis: Long = 30_000,
    ): ThreadPoolExecutor =
        ThreadPoolExecutor(
                1,
                1,
                idleMillis,
                TimeUnit.MILLISECONDS,
                LinkedBlockingQueue<Runnable>(),
                { task -> Thread(task, name).apply { isDaemon = daemon } },
            )
            .apply { allowCoreThreadTimeOut(true) }
}
