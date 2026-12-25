package net.ryuya_dev.galaxyglass

import android.app.ActivityManager
import android.content.Context
import dev.ryuya.xposedkit.AppCrashGuard
import dev.ryuya.xposedkit.CrashGuardPolicy
import dev.ryuya.xposedkit.CrashGuardState
import dev.ryuya.xposedkit.CrashGuardStorage
import java.io.File
import java.io.IOException

/** ホストの非公開領域に起動試行を記録し、正常起動を確認できたら解除する。 */
class CrashGuard private constructor(
    private val file: File,
    private val state: CrashGuardState,
    private val isBlocked: Boolean,
) {
    // 3回目は次回の起動が停止対象になるが、今回の正常起動はまだ確認できる。
    fun blocked(): Boolean = isBlocked

    @Synchronized
    fun healthy() {
        if (blocked()) return
        val healthy = CrashGuardPolicy.evaluateHealthy(BuildConfig.VERSION_CODE, state.scopeSignature, state.resetEpoch)
        CrashGuardStorage.write(file, healthy, onWarn = { _, error ->
            HookEntry.log("GUARD_HEALTH_WRITE_ERROR ${error?.javaClass?.simpleName}")
        })
    }

    companion object {
        const val FILE: String = "net.ryuya_dev.galaxyglass.guard"
        private const val SYSTEM_UI_PREFIX = "com.android.systemui:"
        private val appearanceHelpers = setOf("edgelighting", "screenshot", "appclips.screenshot", "fgservices", "multiwindowui")
        private val hostGuard = AppCrashGuard(FILE, "GalaxyGlassTools")

        internal fun isSystemUiAppearanceHelper(process: String?): Boolean =
            process?.startsWith(SYSTEM_UI_PREFIX) == true && process.removePrefix(SYSTEM_UI_PREFIX) in appearanceHelpers

        internal fun systemUiFiles() = listOf(FILE) + appearanceHelpers.map { "$FILE.$it" }

        @JvmStatic
        @Throws(Exception::class)
        fun enter(context: Context): CrashGuard = enter(context, context.packageName, FILE)

        internal fun resume(context: Context): CrashGuard = resume(context, FILE)

        /** メインの既存記録を維持し、サブプロセスは実名ごとに異なるファイルへ保存する。 */
        internal fun captureFile(process: String): String {
            if (process == GlassTargets.CAPTURE) return FILE
            require(process.startsWith("${GlassTargets.CAPTURE}:"))
            val suffix = process.substringAfter(':')
            require(suffix.matches(Regex("[a-zA-Z0-9._-]+")))
            return "$FILE.capture.$suffix"
        }

        internal fun enterCapture(context: Context, process: String): CrashGuard =
            enter(context, process, captureFile(process))

        internal fun resumeCapture(context: Context, process: String): CrashGuard =
            resume(context, captureFile(process))

        internal fun resumeAppearanceHelper(context: Context, process: String): CrashGuard {
            val file = if (isSystemUiAppearanceHelper(process)) "$FILE.${process.removePrefix(SYSTEM_UI_PREFIX)}"
                else "$FILE.systemapp.${process.substringAfter(':', "main")}"
            return resume(context, file)
        }

        internal fun enterSystemUiAppearanceHelper(context: Context, process: String): CrashGuard {
            require(isSystemUiAppearanceHelper(process))
            return enter(context, process, "$FILE.${process.removePrefix(SYSTEM_UI_PREFIX)}")
        }

        internal fun resumeApplicationGlass(context: Context, process: String, wasBlocked: Boolean): CrashGuard =
            // ブロック済みなら現行版の署名・版番号・手動解除時刻で再判定する。
            // 継続中の正常な試行は 3 回目でも再加算しない。
            if (wasBlocked) enterApplicationGlass(context, process) else resume(context, applicationGlassFile(process))

        internal fun enterApplicationGlass(context: Context, process: String): CrashGuard {
            val recovery = if (process == "com.android.chrome") "chrome-custom-tab-background" else null
            return enter(context, process, applicationGlassFile(process), recovery)
        }

        private fun applicationGlassFile(process: String): String {
            val suffix = process.substringAfter(':', "main").replace(Regex("[^a-zA-Z0-9._-]"), "_")
            return "$FILE.systemapp.$suffix"
        }

        /** 稼働中の世代を引き継ぐため、試行の追加や次回起動の停止判定は行わない。 */
        private fun resume(context: Context, fileName: String): CrashGuard {
            val file = File(context.filesDir, fileName)
            return CrashGuard(file, CrashGuardStorage.read(file, onWarn = ::storageFailure), isBlocked = false)
        }

        private fun enter(
            context: Context, processName: String, fileName: String, recovery: String? = null,
        ): CrashGuard {
            val file = File(context.filesDir, fileName)
            val saved = CrashGuardStorage.read(file, onWarn = ::storageFailure)
            val hostSignature = hostGuard.hostSignature(context)
            val scopeSignature = if (recovery == null) hostSignature else "$hostSignature|$recovery"
            val resetEpoch = ConfigProvider.guardResetEpoch(context).takeIf { it > 0L } ?: saved.resetEpoch

            // 意図的な再起動やバックグラウンドの ANR では、未確認の試行を連続失敗に含めない。
            val current = if (saved.strikes > 0 && saved.lastAttemptAtMs > 0L &&
                previousExit(context, processName, saved.lastAttemptAtMs) == StartupPolicy.Exit.INTENTIONAL
            ) {
                CrashGuardPolicy.evaluateHealthy(saved.moduleVersion, saved.scopeSignature, saved.resetEpoch)
            } else saved
            val (allowed, next) = CrashGuardPolicy.evaluateBegin(
                current, BuildConfig.VERSION_CODE, scopeSignature, resetEpoch,
            )
            // 停止が確定したら終了履歴の照合を終え、フックを開始しなかった世代の終了で解除しない。
            val stored = if (allowed) next else next.copy(lastAttemptAtMs = 0L)
            if (stored != saved) CrashGuardStorage.write(file, stored, onWarn = ::storageFailure)
            if (allowed && current.disabled) {
                HookEntry.log(
                    if (current.resetEpoch != resetEpoch) {
                        "GUARD_RESET_BY_USER process=$processName epoch=${current.resetEpoch}->$resetEpoch"
                    } else {
                        "GUARD_RESET_ON_VERSION_CHANGE process=$processName " +
                            "module=${current.moduleVersion}->${BuildConfig.VERSION_CODE}"
                    },
                )
            }
            return CrashGuard(file, stored, isBlocked = !allowed)
        }

        internal fun matchesExit(process: String, start: Long, exitProcess: String?, timestamp: Long) =
            exitProcess == process && timestamp >= start

        private fun previousExit(context: Context, processName: String, startedAtMs: Long): StartupPolicy.Exit {
            return try {
                val manager = context.getSystemService(ActivityManager::class.java)
                // 記録した試行の直後に終了した同名プロセスを選び、後続の起動の終了理由と混同しない。
                val exit = manager?.getHistoricalProcessExitReasons(context.packageName, 0, 8)
                    ?.filter { matchesExit(processName, startedAtMs, it.processName, it.timestamp) }
                    ?.minByOrNull { it.timestamp } ?: return StartupPolicy.Exit.UNKNOWN
                StartupPolicy.classifyExit(exit.reason, exit.importance, exit.description)
            } catch (_: RuntimeException) {
                StartupPolicy.Exit.UNKNOWN
            }
        }

        // 試行を記録できない場合は従来どおり呼び出し元でフックの開始を見送る。
        private fun storageFailure(message: String, error: Throwable?): Nothing = throw IOException(message, error)
    }
}
