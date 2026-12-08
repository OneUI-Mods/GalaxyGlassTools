package net.ryuya_dev.galaxyglass

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.provider.Settings

class ConfigProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = checkNotNull(context)
        val uid = Binder.getCallingUid()
        val host = callingPackage
        val self = uid == Process.myUid()
        if (method == METHOD_GUARD_STATE) {
            val callerPackages = resolveCallerPackages(app, uid)
            val allowed = isAllowedGuardStateCaller(
                uid = uid,
                myUid = Process.myUid(),
                callingPackage = host,
                callerPackages = callerPackages,
                knownHosts = GlassTargets.HOSTS,
                isInstalledPackage = { pkg ->
                    runCatching {
                        app.packageManager.getApplicationInfo(pkg, 0)
                        true
                    }.getOrDefault(false)
                },
            )
            if (!allowed) throw SecurityException("Unsupported caller")
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return Bundle().apply {
                putLong(GUARD_RESET_EPOCH, prefs.getLong(GUARD_RESET_EPOCH, 0L))
            }
        }
        val knownHost = uid / 100000 == 0 && host in GlassTargets.HOSTS &&
            app.packageManager.getPackagesForUid(uid)?.contains(host) == true
        if (!self && !knownHost) throw SecurityException("Unsupported caller")
        return when (method) {
            "config" -> {
                val token = Binder.clearCallingIdentity()
                try {
                    GlassSettings.migrate(app)
                    GlassSettings.snapshot(app)
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
            }
            "report_status" -> {
                require(knownHost && host == extras?.getString("host"))
                val data = requireNotNull(extras)
                val feature = requireNotNull(data.getString("feature"))
                require(feature.matches(Regex("glass_[a-z0-9_]{1,90}")))
                val state = data.getString("state", "ERROR")
                require(state in STATUS)
                val key = "$host.$feature"
                app.getSharedPreferences("host_status", Context.MODE_PRIVATE).edit()
                    .putString("$key.state", state)
                    .putString("$key.detail", data.getString("detail").orEmpty().take(512))
                    .putInt("$key.boot", Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1))
                    .putInt("$key.version", data.getInt("version"))
                    .apply()
                Bundle.EMPTY
            }
            else -> throw UnsupportedOperationException(method)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    companion object {
        val URI: Uri by lazy { Uri.parse("content://net.ryuya_dev.galaxyglass.config/modes") }
        const val PREFS = "modes"
        const val GUARD_RESET_EPOCH = "guard_reset_epoch"
        const val METHOD_GUARD_STATE = "guard_state"
        private val guardResetLock = Any()
        private val STATUS = setOf("OFF", "READY", "DRAWN", "CRASH_GUARD", "UNSUPPORTED",
            "FOUND", "NATIVE_BLUR", "REFRACTED")

        /** GUI からクラッシュ保護解除エポックを同期永続化（`commit()`）し、各ホストの次回起動時にブロックを解除させる。 */
        fun resetCrashGuard(context: Context): Long {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val nextEpoch = synchronized(guardResetLock) {
                val prev = prefs.getLong(GUARD_RESET_EPOCH, 0L)
                val next = maxOf(System.currentTimeMillis(), prev + 1L)
                prefs.edit().putLong(GUARD_RESET_EPOCH, next).commit()
                next
            }
            val statusPrefs = context.getSharedPreferences("host_status", Context.MODE_PRIVATE)
            val editor = statusPrefs.edit()
            var clearedAny = false
            for ((key, value) in statusPrefs.all) {
                if (key.endsWith(".state") && value == "CRASH_GUARD") {
                    editor.remove(key)
                    clearedAny = true
                }
            }
            if (clearedAny) editor.commit()
            context.contentResolver.notifyChange(URI, null)
            return nextEpoch
        }

        /** ホスト側から最新のクラッシュ保護解除エポックを不安定クライアント経由で取得する。 */
        fun guardResetEpoch(context: Context): Long = runCatching {
            val client = context.contentResolver.acquireUnstableContentProviderClient(URI)
                ?: return@runCatching 0L
            try {
                client.call(METHOD_GUARD_STATE, null, null)
                    ?.getLong(GUARD_RESET_EPOCH, 0L) ?: 0L
            } finally {
                runCatching { client.close() }
            }
        }.getOrDefault(0L)

        private fun resolveCallerPackages(context: Context, uid: Int): Set<String> {
            val direct = context.packageManager.getPackagesForUid(uid).orEmpty()
            if (direct.isNotEmpty()) return direct.toSet()
            // 仕事用プロファイル UID（userId > 0）で直接解決できない場合は同一 appId を確認する。
            val appId = uid % 100000
            return if (appId != uid) {
                context.packageManager.getPackagesForUid(appId).orEmpty().toSet()
            } else emptySet()
        }

        /**
         * `METHOD_GUARD_STATE` 呼び出し元の認可判定。
         * 自アプリおよびオーナーユーザーに加え、対象ホストまたはインストール済みアプリに一致する
         * 仕事用プロファイル（`uid / 100000 != 0`）からのリセットエポック参照を許可する。
         */
        internal fun isAllowedGuardStateCaller(
            uid: Int,
            myUid: Int,
            callingPackage: String?,
            callerPackages: Set<String>,
            knownHosts: Set<String>,
            isInstalledPackage: (String) -> Boolean,
        ): Boolean {
            if (uid == myUid) return true
            if (uid / 100000 == 0) return true
            if (callerPackages.isEmpty()) return false
            if (callingPackage != null && callingPackage !in callerPackages) return false
            return callerPackages.any { pkg -> pkg in knownHosts || isInstalledPackage(pkg) }
        }
    }
}
