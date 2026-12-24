package net.ryuya_dev.galaxyglass

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.UnlockGate
import java.lang.ref.WeakReference

/** 初回のロック解除まで暗号化された設定の読み取りとモジュールの探索処理を待つ。 */
internal object HostStartupGate {
    fun unlocked(context: Context): Boolean = UnlockGate.isUnlocked(context)

    fun whenUnlocked(app: Application, ready: (Activity?) -> Unit): CancelHandle {
        if (app.packageName != GlassTargets.LAUNCHER) return UnlockGate.whenUnlocked(app) { ready(null) }
        if (unlocked(app)) {
            ready(null)
            return CancelHandle.NO_OP
        }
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
        val waiting =
            UnlockGate.run(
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
                    app.registerActivityLifecycleCallbacks(lifecycle)
                    try {
                        receiverContext.registerReceiver(
                            receiver,
                            IntentFilter(Intent.ACTION_USER_UNLOCKED),
                            Context.RECEIVER_NOT_EXPORTED,
                        )
                    } catch (error: Throwable) {
                        runCatching { app.unregisterActivityLifecycleCallbacks(lifecycle) }
                        home.clear()
                        throw error
                    }
                    // 通常の解除通知でも onUnlocked より先に呼ばれるので、ホームの参照はここでは残す。
                    CancelHandle {
                        runCatching { receiverContext.unregisterReceiver(receiver) }
                        runCatching { app.unregisterActivityLifecycleCallbacks(lifecycle) }
                    }
                },
                onUnlocked = {
                    val activity = home.get()?.takeUnless { it.isDestroyed }
                    home.clear()
                    ready(activity)
                },
            )
        return CancelHandle {
            waiting.cancel()
            home.clear()
        }
    }
}
