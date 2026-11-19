package com.ltt.gkd.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.ltt.gkd.notification.health.ListenerFixer
import com.ltt.gkd.notification.service.FoxNotificationListener
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 看门狗闹钟接收器（§5.64）：进程被回收后可被系统重新拉起，执行一次轻量自愈。
 *
 * 只做三件事，必须远小于广播超时（后台广播 60 秒）：
 * 1. 续排下次闹钟（先排期，保证链条不断）；
 * 2. 无障碍/通知监听"已启用但未连接"时走特权通道强制重绑；
 * 3. 补一次 WorkManager 排程（用户清缓存/升级后周期任务可能丢失）。
 *
 * 注意：进程刚被闹钟拉起时所有实例必然为空，给系统 15 秒自绑窗口，
 * 避免把"正在绑定"误判成"掉绑"而反复写 Secure 设置。
 */
class WatchdogReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CHECK) return
        val pending = goAsync() // 延长广播生命周期，避免协程执行中被回收
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                WatchdogAlarm.schedule(context) // 先续期，异常也不断链
                val uptimeMs = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
                if (uptimeMs >= BIND_GRACE_MS) { // 进程已稳定，实例为空才是真掉绑
                    if (isA11yEnabled(context) && SkipAccessibilityService.instance == null) {
                        Logger.w("event=watchdog_alarm a11y=unbound action=fix")
                        A11yFixer.fixA11yService(context) // 特权通道强制重绑
                    }
                    val listenerGranted = NotificationManagerCompat
                        .getEnabledListenerPackages(context)
                        .contains(context.packageName)
                    if (listenerGranted && FoxNotificationListener.instance == null) {
                        Logger.w("event=watchdog_alarm listener=unbound action=fix")
                        ListenerFixer.fix(context, "watchdog_alarm") // 授权列表强制重绑
                    }
                } else {
                    Logger.d("event=watchdog_alarm skip reason=process_just_started uptime=${uptimeMs}ms")
                }
                ServiceWatchdog.ensureScheduled(context) // WorkManager 兜底排程（幂等）
            } catch (t: Throwable) {
                Logger.w("看门狗闹钟执行失败", t)
            } finally {
                pending.finish()
            }
        }
    }

    /** 无障碍服务是否仍在系统启用列表中（与 A11yFixer 的判定口径一致）。 */
    private fun isA11yEnabled(context: Context): Boolean {
        val target = ComponentName(context, SkipAccessibilityService::class.java)
        val raw = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return raw.split(':').any { item ->
            item.isNotBlank() && (item == target.flattenToString() ||
                ComponentName.unflattenFromString(item) == target)
        }
    }

    companion object {
        const val ACTION_CHECK = "com.ltt.gkd.action.WATCHDOG_ALARM"
        /** 进程启动后的自绑宽限期（毫秒）。 */
        private const val BIND_GRACE_MS = 15_000L
    }
}
