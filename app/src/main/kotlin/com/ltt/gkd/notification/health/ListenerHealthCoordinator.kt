package com.ltt.gkd.notification.health

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ltt.gkd.App
import com.ltt.gkd.R
import com.ltt.gkd.notification.service.FoxNotificationListener
import com.ltt.gkd.ui.health.ListenerHealthActivity
import com.ltt.gkd.util.Logger
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 监听健康协调器：读取系统授权状态 → Binder 探针 → 状态机决策 → 重绑/调度/告警。
 *
 * 设计要点：
 * - 判定不看进程存活，只看“系统 enabled + activeNotifications() 探针成功”双条件；
 * - 每次决策把下一次检查写入 AlarmManager，进程被杀后仍能恢复；
 * - 重绑失败不静默：达到上限后发可点击告警，附“立即重绑”按钮。
 */
object ListenerHealthCoordinator {

    const val ALERT_ID = 2003
    private const val ALERT_MIN_INTERVAL_MS = 30 * 60 * 1000L
    private const val DELIVERY_WRITE_INTERVAL_MS = 60 * 1000L

    @Volatile
    private var lastDeliveryWriteAt = 0L

    /** 重入闸门：多个触发器（启动/亮屏/保活/Alarm）可能同时进来，重复检查会重复重绑与告警。 */
    private val checking = AtomicBoolean(false)

    /** 返回是否健康；调用方（看门狗/保活服务）据此决定是否继续兜底。 */
    fun check(context: Context, trigger: String): Boolean {
        if (!checking.compareAndSet(false, true)) {
            Logger.d("event=listener_health action=skip reason=reentrant trigger=$trigger")
            return false
        }
        return try {
            runCatching { doCheck(context, trigger) }.getOrElse {
                Logger.w("event=listener_health action=error trigger=$trigger error=${it.javaClass.simpleName}")
                false
            }
        } finally {
            checking.set(false) // 无论成败都释放闸门
        }
    }

    private fun doCheck(context: Context, trigger: String): Boolean {
        val store = ListenerHealthStore.of(context)
        val now = System.currentTimeMillis()
        val enabled = NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
        val instance = FoxNotificationListener.instance
        val probeOk = instance?.let {
            runCatching { it.activeNotifications; true }.getOrDefault(false)
        } ?: false
        val snapshot = store.snapshot()
        store.recordCheck(now)

        val decision = ListenerHealthMonitor.evaluate(
            HealthInput(
                enabled = enabled,
                instancePresent = instance != null,
                probeOk = probeOk,
                attempts = snapshot.rebindAttempts,
                nextRebindAt = snapshot.nextRebindAt,
                now = now
            )
        )
        Logger.i(
            "event=listener_health action=${decision.action} reason=${decision.reason} " +
                "trigger=$trigger enabled=$enabled instance=${instance != null} " +
                "probe=$probeOk attempts=${snapshot.rebindAttempts} next=${decision.nextCheckAt}"
        )

        when (decision.action) {
            HealthAction.HEALTHY -> {
                store.recordProbeOk(now)
                if (snapshot.rebindAttempts > 0) store.clearBackoff()
                cancelAlert(context)
                ListenerHealthScheduler.schedule(context, decision.nextCheckAt)
            }
            HealthAction.WAIT -> ListenerHealthScheduler.schedule(context, decision.nextCheckAt)
            HealthAction.REBIND -> {
                performRebind(context, trigger, decision.attempt, decision.nextCheckAt)
            }
            HealthAction.ALERT -> {
                maybeAlert(context, store, snapshot, decision, now)
                ListenerHealthScheduler.schedule(context, decision.nextCheckAt)
            }
            HealthAction.DISABLED -> {
                maybeAlert(context, store, snapshot, decision, now)
                ListenerHealthScheduler.schedule(context, decision.nextCheckAt)
            }
        }
        return decision.action == HealthAction.HEALTHY
    }

    /** 服务回调入口：连接成功即清退避与告警。 */
    fun onConnected(context: Context, now: Long = System.currentTimeMillis()) {
        val store = ListenerHealthStore.of(context)
        store.recordConnected(now)
        store.clearBackoff()
        cancelAlert(context)
        Logger.i("event=listener_connected reason=system_bind attempts=0")
        ListenerHealthScheduler.schedulePeriodic(context)
    }

    /** 服务回调入口：断连先落盘原因与次数，再按退避调度（不立即狂刷 requestRebind）。 */
    fun onDisconnected(context: Context, reason: DisconnectReason, now: Long = System.currentTimeMillis()) {
        val store = ListenerHealthStore.of(context)
        store.recordDisconnected(now, reason)
        Logger.w("event=listener_disconnected reason=${reason.code} count_plus=1")
        ListenerHealthScheduler.schedule(context, now + ListenerHealthMonitor.backoffFor(0))
    }

    /** 一键重绑：记录一次尝试并请求系统重绑，随后由 Alarm 复查。返回请求是否发出。 */
    fun requestRebindNow(context: Context, trigger: String): Boolean {
        return runCatching {
            val store = ListenerHealthStore.of(context)
            val now = System.currentTimeMillis()
            val snapshot = store.snapshot()
            val attempt = snapshot.rebindAttempts + 1
            val nextAt = now + ListenerHealthMonitor.backoffFor(attempt - 1)
            performRebind(context, trigger, attempt, nextAt)
            true
        }.getOrElse {
            Logger.w("event=listener_rebind action=error trigger=$trigger error=${it.javaClass.simpleName}")
            false
        }
    }

    private fun performRebind(context: Context, trigger: String, attempt: Int, nextAt: Long) {
        val store = ListenerHealthStore.of(context)
        val ok = runCatching {
            NotificationListenerService.requestRebind(
                ComponentName(context, FoxNotificationListener::class.java)
            )
        }.isSuccess
        store.recordRebindAttempt(nextAt, if (ok) "requested" else "request_failed")
        Logger.i(
            "event=listener_rebind trigger=$trigger attempt=$attempt requested=$ok next=$nextAt"
        )
        ListenerHealthScheduler.schedule(context, minOf(nextAt, System.currentTimeMillis() + 20_000L))
    }

    private fun maybeAlert(
        context: Context,
        store: ListenerHealthStore,
        snapshot: ListenerHealthSnapshot,
        decision: HealthDecision,
        now: Long
    ) {
        if (now - snapshot.lastAlertAt < ALERT_MIN_INTERVAL_MS) return
        store.recordAlert(now)
        sendAlert(context, decision)
    }

    private fun sendAlert(context: Context, decision: HealthDecision) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val contentIntent = PendingIntent.getActivity(
            context,
            1004,
            Intent(context, ListenerHealthActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val settingsIntent = PendingIntent.getActivity(
            context,
            1005,
            ListenerSettingsIntent.create(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val rebindIntent = PendingIntent.getBroadcast(
            context,
            1006,
            Intent(context, ListenerRebindReceiver::class.java).setAction(ListenerRebindReceiver.ACTION_REBIND),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val disabled = decision.action == HealthAction.DISABLED
        val title = context.getString(
            if (disabled) R.string.listener_disabled_title else R.string.listener_alert_title
        )
        val text = if (disabled) {
            context.getString(R.string.listener_disabled_text)
        } else {
            context.getString(R.string.listener_alert_text, decision.reason, decision.attempt)
        }
        val builder = NotificationCompat.Builder(context, App.CHANNEL_WATCHDOG)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentIntent(if (disabled) settingsIntent else contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (!disabled) {
            builder.addAction(
                0,
                context.getString(R.string.listener_alert_action),
                rebindIntent
            )
        }
        runCatching { nm.notify(ALERT_ID, builder.build()) }
            .onFailure { Logger.w("监听健康告警通知发送失败", it) }
    }

    private fun cancelAlert(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(ALERT_ID)
        }.onFailure { Logger.d("取消监听健康告警通知失败", it) }
    }

    /** 通知到达时调用；60 秒节流避免每来一条通知都写盘。 */
    fun recordDelivery(context: Context, now: Long = System.currentTimeMillis()) {
        if (now - lastDeliveryWriteAt < DELIVERY_WRITE_INTERVAL_MS) return
        lastDeliveryWriteAt = now
        ListenerHealthStore.of(context).recordDelivery(now)
    }

    /** 断连原因分类：系统仍启用但厂商在激进省电名单 → 判定为冻结，否则按系统解绑处理。 */
    fun classifyDisconnect(context: Context): DisconnectReason {
        val stillEnabled = NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
        return if (stillEnabled && DeviceLimitChecker.isAggressiveOem()) {
            DisconnectReason.OEM_FREEZE
        } else {
            DisconnectReason.SYSTEM_UNBIND
        }
    }
}
