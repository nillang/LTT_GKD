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
import kotlinx.coroutines.CoroutineScope // 导入协程作用域（诊断包导出专用 IO 作用域）
import kotlinx.coroutines.launch // 导入 launch 扩展（在导出作用域内启动协程）
import kotlinx.coroutines.Dispatchers // 导入调度器（IO 线程池，重 IO 不占主线程）
import kotlinx.coroutines.SupervisorJob // 导入监督 Job（导出失败不传染其他协程）
import kotlinx.coroutines.flow.first // 导入 Flow 首值挂起扩展（读取功能开关）
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 监听健康协调器：读取系统授权状态 → Binder 探针 → 状态机决策 → 重绑/调度/告警。
 *
 * 设计要点：
 * - 判定不看进程存活，只看“系统 enabled + activeNotifications() 探针成功”双条件；
 * - 每次决策把下一次检查写入 AlarmManager，进程被杀后仍能恢复；
 * - 重绑失败不静默：达到上限后发可点击告警，并**继续 30 分钟一次的低频重绑**——
 *   告警是"叫用户来救"，不代表程序放弃自救（requestRebind 在 ColorOS 历史成功率为 0，
 *   但系统偶尔会在重启很久之后才愿意重新绑定，停止尝试等于永久失效）。
 */
object ListenerHealthCoordinator {

    const val ALERT_ID = 2003
    private const val ALERT_MIN_INTERVAL_MS = 30 * 60 * 1000L
    private const val DELIVERY_WRITE_INTERVAL_MS = 60 * 1000L

    /** 重绑后的快速复查间隔：抢占系统绑定窗口。ALERT 期不适用（会退化成忙循环）。 */
    private const val FAST_VERIFY_MS = 20_000L

    @Volatile
    private var lastDeliveryWriteAt = 0L

    /** 重入闸门：多个触发器（启动/亮屏/保活/Alarm）可能同时进来，重复检查会重复重绑与告警。 */
    private val checking = AtomicBoolean(false)

    /**
     * 返回是否健康；调用方（看门狗/保活服务）据此决定是否继续兜底。
     *
     * 所有触发路径（app_start / alarm / watchdog / keepalive）都必须经过本函数，
     * 功能开关判断因此收敛在此处：关闭后撤销常驻告警并取消闹钟，
     * 否则用户关掉通知过滤仍会被周期唤醒，且不可滑除的告警会永久留在通知栏。
     */
    suspend fun check(context: Context, trigger: String): Boolean {
        if (!checking.compareAndSet(false, true)) {
            Logger.d("event=listener_health action=skip reason=reentrant trigger=$trigger")
            return false
        }
        return try {
            // 开关读取必须在异常保护内：DataStore 读取失败若直接抛出，本次既不检查也不排程，
            // 而闹钟是进程被杀后唯一的唤醒来源，断链等于永久失去自救能力
            val featureOn = runCatching { App.get().settings.notificationEnabled.first() }
                .getOrElse {
                    Logger.w("event=listener_health action=error trigger=$trigger step=read_switch")
                    true // 读取失败按"开启"处理：宁可多检查一次，不可漏掉恢复机会
                }
            if (!featureOn) {
                // 收尾本身也可能失败（撤销通知/取消闹钟），失败不应让检查整体判为异常退出
                runCatching { onFeatureDisabled(context) }
                    .onFailure { Logger.w("监听健康收尾失败（功能已关闭）", it) }
                Logger.i("event=listener_health action=skip reason=feature_disabled trigger=$trigger")
                false
            } else {
                runCatching { doCheck(context, trigger) }.getOrElse {
                    Logger.w("event=listener_health action=error trigger=$trigger error=${it.javaClass.simpleName}")
                    // 异常兜底重排：doCheck 各分支本会自行排程，异常路径不会，
                    // 这里补一次，否则闹钟断链后无人再唤醒（BootReceiver 只在开机时排一次）
                    ListenerHealthScheduler.schedulePeriodic(context)
                    false
                }
            }
        } finally {
            checking.set(false) // 无论成败都释放闸门
        }
    }

    /**
     * 通知过滤功能被关闭时的收尾：撤销常驻告警 + 取消周期唤醒。
     *
     * 告警是不可滑除的常驻通知，必须存在代码撤销路径；闹钟若留着，
     * 关闭功能后仍会每 30 分钟唤醒进程做一次无意义的检查。
     */
    fun onFeatureDisabled(context: Context) {
        cancelAlert(context)
        ListenerHealthScheduler.cancel(context)
    }

    private suspend fun doCheck(context: Context, trigger: String): Boolean {
        val store = ListenerHealthStore.of(context)
        val now = System.currentTimeMillis()
        val enabled = NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
        val instance = FoxNotificationListener.instance
        val probeOk = instance?.let {
            runCatching { it.activeNotifications; true }.getOrDefault(false)
        } ?: false
        val snapshot = store.snapshot()
        // 连续"已启用但实例不存在"计数：vivo FORCE STOP 后 enabled 恒为 true 且无断连回调，
        // 只能靠检查的连续性区分"瞬态绑定竞态"与"真被冻结"。
        val unboundStreak = if (enabled && instance == null) {
            store.recordUnbound()
        } else {
            store.clearUnbound()
            0
        }
        store.recordCheck(now)

        val decision = ListenerHealthMonitor.evaluate(
            HealthInput(
                enabled = enabled,
                instancePresent = instance != null,
                probeOk = probeOk,
                attempts = snapshot.rebindAttempts,
                nextRebindAt = snapshot.nextRebindAt,
                now = now,
                attemptsWindowStartAt = snapshot.attemptsWindowStartAt,
                unboundStreak = unboundStreak
            )
        )
        Logger.i(
            "event=listener_health action=${decision.action} reason=${decision.reason} " +
                "trigger=$trigger enabled=$enabled instance=${instance != null} " +
                "probe=$probeOk attempts=${snapshot.rebindAttempts} streak=$unboundStreak " +
                "decay=${decision.decayAttempts} windowStart=${snapshot.attemptsWindowStartAt} " +
                "next=${decision.nextCheckAt}"
        )

        when (decision.action) {
            HealthAction.HEALTHY -> {
                store.recordProbeOk(now)
                store.clearUnbound()
                if (snapshot.rebindAttempts > 0) store.clearBackoff()
                cancelAlert(context)
                ListenerHealthScheduler.schedule(context, decision.nextCheckAt)
            }
            HealthAction.WAIT -> {
                // 仍在退避期但计数已超窗：立即复位，使到点的那次检查重新走快速序列
                if (decision.decayAttempts) store.clearBackoff()
                ListenerHealthScheduler.schedule(context, decision.nextCheckAt)
            }
            HealthAction.REBIND -> {
                performRebind(
                    context = context,
                    trigger = trigger,
                    attempt = decision.attempt,
                    nextAt = decision.nextCheckAt,
                    decay = decision.decayAttempts
                )
            }
            HealthAction.ALERT -> {
                // 告警与自救并行：ALERT 不是终态。用 30 分钟低频重试，
                // 且不做 20 秒快速复查（否则 30 分钟间隔被压成 20 秒，退化为忙循环）
                val alerted = maybeAlert(context, store, snapshot, decision, now)
                if (alerted) exportDiagnosticsQuietly(context, trigger) // 告警瞬间固化日志证据
                // §5.64：系统授权列表仍含本包但 Live listeners 为空时，requestRebind 永远失败。
                // 只有制造一次授权列表变化才能让系统重新绑定（需 WRITE_SECURE_SETTINGS，无权限自动跳过）
                ListenerFixer.fix(context, trigger)
                // 退避未到点不重绑：KeepAliveService 每 30 秒调用一次 check，
                // 旧实现会在 ALERT 状态下每次都 performRebind（实测 attempts 涨到 500+，纯空转）。
                // 到点后仍按决策给出的 15/30 分钟节奏重试。
                if (now >= snapshot.nextRebindAt) {
                    performRebind(
                        context = context,
                        trigger = trigger,
                        attempt = decision.attempt,
                        nextAt = decision.nextCheckAt,
                        decay = false,
                        fastVerify = false
                    )
                } else {
                    Logger.d("event=listener_rebind skip reason=backoff next=${snapshot.nextRebindAt}")
                    ListenerHealthScheduler.schedule(context, decision.nextCheckAt)
                }
            }
            HealthAction.DISABLED -> {
                val alerted = maybeAlert(context, store, snapshot, decision, now)
                if (alerted) exportDiagnosticsQuietly(context, trigger) // 未授权同样留存证据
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
        // 结构化断连事件已由 FoxNotificationListener（真实回调点）统一输出，这里不再重复，
        // 避免同一事件在日志里出现两次把断连次数统计翻倍
        ListenerHealthScheduler.schedule(context, now + ListenerHealthMonitor.backoffFor(0))
    }

    /** 一键重绑：记录一次尝试并请求系统重绑，随后由 Alarm 复查。返回请求是否发出。 */
    fun requestRebindNow(context: Context, trigger: String): Boolean {
        return runCatching {
            val store = ListenerHealthStore.of(context)
            val now = System.currentTimeMillis()
            val snapshot = store.snapshot()
            // 用户主动点击视为新一轮自救：计数已耗尽时先复位，让退避序列从第一次的
            // 30 秒重新开始；否则点完立刻又落回 ALERT 分支，用户会感觉"点了没用"
            val exhausted = snapshot.rebindAttempts >= ListenerHealthMonitor.MAX_ATTEMPTS
            if (exhausted) store.clearBackoff()
            val attempt = if (exhausted) 1 else snapshot.rebindAttempts + 1
            val nextAt = now + ListenerHealthMonitor.backoffFor(attempt - 1)
            performRebind(context, trigger, attempt, nextAt)
            Logger.i(
                "event=listener_rebind_reset reason=manual_click trigger=$trigger exhausted=$exhausted"
            )
            true
        }.getOrElse {
            Logger.w("event=listener_rebind action=error trigger=$trigger error=${it.javaClass.simpleName}")
            false
        }
    }

    /**
     * 执行一次重绑请求并落盘计数。
     *
     * @param decay 本次是否先复位计数与锚点（计数超衰减窗口时为 true）
     * @param fastVerify 重绑后是否用 [FAST_VERIFY_MS] 快速复查；ALERT 期必须为 false，
     *   否则 30 分钟的低频间隔会被压成 20 秒，退化为永久忙循环
     */
    private fun performRebind(
        context: Context,
        trigger: String,
        attempt: Int,
        nextAt: Long,
        decay: Boolean = false,
        fastVerify: Boolean = true
    ) {
        val store = ListenerHealthStore.of(context)
        // 先复位再自增：顺序不能反，否则本次写入会把计数重新累加到旧值上，衰减失效
        if (decay) store.clearBackoff()
        val ok = runCatching {
            NotificationListenerService.requestRebind(
                ComponentName(context, FoxNotificationListener::class.java)
            )
        }.isSuccess
        store.recordRebindAttempt(System.currentTimeMillis(), nextAt, if (ok) "requested" else "request_failed")
        Logger.i(
            "event=listener_rebind trigger=$trigger attempt=$attempt requested=$ok " +
                "decay=$decay next=$nextAt"
        )
        val scheduleAt = if (fastVerify) {
            minOf(nextAt, System.currentTimeMillis() + FAST_VERIFY_MS)
        } else {
            nextAt
        }
        ListenerHealthScheduler.schedule(context, scheduleAt)
    }

    /** @return 是否真的发出了告警（被 30 分钟节流挡住时为 false），作为自动导出诊断包的闸门。 */
    private fun maybeAlert(
        context: Context,
        store: ListenerHealthStore,
        snapshot: ListenerHealthSnapshot,
        decision: HealthDecision,
        now: Long
    ): Boolean {
        if (now - snapshot.lastAlertAt < ALERT_MIN_INTERVAL_MS) return false
        store.recordAlert(now)
        sendAlert(context, decision)
        return true
    }

    /** 诊断包导出专用 IO 作用域：与调用方线程解耦，健康页（主线程）触发时也不会阻塞 UI。 */
    private val exportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 导出闸门：告警虽有 30 分钟节流，仍防上一次打包未完成时堆叠触发。 */
    private val exporting = AtomicBoolean(false)

    /**
     * 告警瞬间自动导出诊断包（含外部副本）。
     *
     * 只在真的发出告警时执行（由 [maybeAlert] 的返回值把关，天然受 30 分钟节流约束），
     * 避免每轮检查都做 zip 打包这类重 IO。目的：故障发生的当时就固化"日志 + 设备信息 +
     * 监听健康"三样证据，而不是等用户到电脑前手工点导出——那时日志现场可能已被滚动清理。
     *
     * 切到独立 IO 作用域执行：本方法可能由健康页的主线程协程调用，而打包会读全量日志，
     * 同步执行将阻塞主线程（审查报告列为首要 ANR 面）。导出失败不影响告警与重绑主链路。
     */
    private fun exportDiagnosticsQuietly(context: Context, trigger: String) {
        if (!exporting.compareAndSet(false, true)) {
            Logger.d("event=listener_health_diagnostic action=skip reason=already_exporting trigger=$trigger")
            return
        }
        // 只取 applicationContext：导出协程生命周期长于调用方，持有 Activity 上下文会泄漏
        val appContext = context.applicationContext
        exportScope.launch {
            try {
                val (_, external) = com.ltt.gkd.diagnostics.DiagnosticsExporter
                    .exportWithExternalCopy(appContext)
                Logger.i("event=listener_health_diagnostic trigger=$trigger external=${external?.name ?: "none"}")
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t // 取消不是故障，向上重抛
                Logger.w("告警时自动导出诊断包失败", t)
            } finally {
                exporting.set(false) // 无论成败都释放闸门
            }
        }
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
        // 打开小狐本体：Android 会把包从 stopped 态恢复，这是 vivo FORCE STOP 后
        // 唯一能让系统重新绑定监听的动作（requestRebind 在该状态下永远失败）
        val appIntent = PendingIntent.getActivity(
            context,
            1007,
            Intent(context, com.ltt.gkd.ui.main.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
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
        } else if (decision.reason == "force_stopped") {
            context.getString(R.string.listener_alert_force_stopped_text)
        } else {
            context.getString(R.string.listener_alert_text, decision.reason, decision.attempt)
        }
        val builder = NotificationCompat.Builder(context, App.CHANNEL_WATCHDOG)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            // 已授权但掉绑时点击直达小狐本体：打开动作会清除 stopped 态，比"进设置页拨开关"
            // 更接近用户实际需要的恢复路径（force stop 场景下设置页开关看起来仍是开的）
            .setContentIntent(if (disabled) settingsIntent else appIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (disabled) {
            // 未授权：用户点通知去授权后系统会绑定监听，走 onConnected 撤销，可滑除
            builder.setAutoCancel(true)
        } else {
            // 已授权但掉绑：保持常驻直到监听恢复或用户关闭通知过滤功能（cancelAlertPublic）。
            // 不可滑除是刻意的——滑掉后用户会误以为问题已解决，而拦截仍在静默失效
            builder.setOngoing(true)
            builder.setAutoCancel(false)
            builder.addAction(
                0,
                context.getString(R.string.listener_alert_action),
                rebindIntent
            )
            // 第二动作是设置页：小狐本体之外，用户仍可回到通知使用权详情页手动重开
            builder.addAction(
                0,
                context.getString(R.string.listener_alert_settings_action),
                settingsIntent
            )
            // 第三动作保留健康页入口：断连次数/最近连接时间/后台限制自检都在那里，
            // 是排查"为什么没恢复"的唯一可视入口
            builder.addAction(
                0,
                context.getString(R.string.listener_health_title),
                contentIntent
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
