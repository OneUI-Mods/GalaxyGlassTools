package net.ryuya_dev.galaxyglass

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.UserManager
import java.lang.ref.WeakReference

/** 初回のロック解除まで暗号化された設定の読み取りとモジュールの探索処理を待つ。 */
internal object HostStartupGate {
    fun unlocked(context: Context): Boolean =
        context.getSystemService(UserManager::class.java)?.isUserUnlocked == true

    fun whenUnlocked(app: Application, ready: (Activity?) -> Unit): () -> Unit {
        if (unlocked(app)) {
            ready(null)
            return {}
        }
        val tracksHome = app.packageName == GlassTargets.LAUNCHER
        var home = WeakReference<Activity>(null)
        val lifecycle =
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, state: Bundle?) {
                    if (GlassHost.isHomeActivity(activity.javaClass.name))
                        home = WeakReference(activity)
                }

                override fun onActivityResumed(activity: Activity) =
                    onActivityCreated(activity, null)

                override fun onActivityDestroyed(activity: Activity) {
                    if (home.get() === activity) home.clear()
                }

                override fun onActivityStarted(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            }
        val cancel =
            UnlockStartup(
                isUnlocked = { unlocked(app) },
                subscribe = { check ->
                    // アプリの接続処理後に外側のコンテキストが変わっても、登録時と同じ参照で解除する。
                    val receiverContext = app.createDeviceProtectedStorageContext()
                    val receiver =
                        object : BroadcastReceiver() {
                            override fun onReceive(context: Context, intent: Intent) {
                                if (intent.action == Intent.ACTION_USER_UNLOCKED) check()
                            }
                        }
                    if (tracksHome) app.registerActivityLifecycleCallbacks(lifecycle)
                    try {
                        receiverContext.registerReceiver(
                            receiver,
                            IntentFilter(Intent.ACTION_USER_UNLOCKED),
                            Context.RECEIVER_NOT_EXPORTED,
                        )
                    } catch (error: RuntimeException) {
                        if (tracksHome) runCatching { app.unregisterActivityLifecycleCallbacks(lifecycle) }
                        throw error
                    }
                    val removeListener: () -> Unit = {
                        runCatching { receiverContext.unregisterReceiver(receiver) }
                        if (tracksHome) runCatching { app.unregisterActivityLifecycleCallbacks(lifecycle) }
                    }
                    removeListener
                },
            ).run {
                val activity = home.get()?.takeUnless { it.isDestroyed }
                home.clear()
                ready(activity)
            }
        return {
            cancel()
            home.clear()
        }
    }
}
