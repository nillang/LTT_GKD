package com.ltt.gkd.notification.health

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.ltt.gkd.util.Logger

/**
 * AlarmManager 调度：setAndAllowWhileIdle 在 Doze 下仍可唤醒（WorkManager 的 15 分钟下限
 * 与 OEM 延迟在掉绑场景太慢）。使用非精确闹钟，避免申请 SCHEDULE_EXACT_ALARM 权限；
 * 每次触发后由协调器按状态机决定下一次时间。
 */
object ListenerHealthScheduler {

    private const val REQUEST_CODE = 3001

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, ListenerHealthReceiver::class.java).setAction(ListenerHealthReceiver.ACTION_CHECK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun schedule(context: Context, atMillis: Long) {
        runCatching {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val safeAt = maxOf(atMillis, System.currentTimeMillis() + 5_000L)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, safeAt, pendingIntent(context))
        }.onFailure { Logger.w("监听健康检查闹钟排程失败", it) }
    }

    fun schedulePeriodic(context: Context) {
        schedule(context, System.currentTimeMillis() + ListenerHealthMonitor.PERIODIC_CHECK_MS)
    }

    fun cancel(context: Context) {
        runCatching {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            am.cancel(pendingIntent(context))
        }.onFailure { Logger.d("取消监听健康检查闹钟失败", it) }
    }
}
