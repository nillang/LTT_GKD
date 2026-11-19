package com.ltt.gkd.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.ltt.gkd.util.Logger

/**
 * 无障碍看门狗闹钟（§5.64）。
 *
 * WorkManager 周期任务下限 15 分钟且会被国产 ROM 大幅延迟（Doze/后台管控），
 * 进程被杀后常常数小时不执行。`setAndAllowWhileIdle` 闹钟是系统级唤醒通道：
 * 进程被普通回收后仍能重新拉起进程执行一次轻量自愈（重绑无障碍/通知监听）。
 *
 * 与 [com.ltt.gkd.notification.health.ListenerHealthScheduler] 并列，互不替代：
 * 前者只管通知监听，本闹钟负责无障碍 + 兜底调度。
 */
object WatchdogAlarm {

    /** 检查间隔：15 分钟（Doze 下 setAndAllowWhileIdle 的最低实际频率）。 */
    const val INTERVAL_MS = 15 * 60 * 1000L

    private const val REQUEST_CODE = 3002

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, WatchdogReceiver::class.java).setAction(WatchdogReceiver.ACTION_CHECK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** 排下一次检查；每次触发后由 [WatchdogReceiver] 自动续期。 */
    fun schedule(context: Context, atMillis: Long = System.currentTimeMillis() + INTERVAL_MS) {
        runCatching {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            // 至少留 1 分钟，避免异常状态下退化成忙循环
            val safeAt = maxOf(atMillis, System.currentTimeMillis() + 60_000L)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, safeAt, pendingIntent(context))
            Logger.d("event=watchdog_alarm scheduled_at=$safeAt")
        }.onFailure { Logger.w("看门狗闹钟排程失败", it) }
    }
}
