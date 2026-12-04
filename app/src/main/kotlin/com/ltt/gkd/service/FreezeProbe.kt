package com.ltt.gkd.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ltt.gkd.App
import com.ltt.gkd.ui.guide.KeepAliveGuideActivity
import com.ltt.gkd.util.ForegroundResolver
import com.ltt.gkd.util.Logger
import com.ltt.gkd.util.OemSettingsIntents
import com.ltt.gkd.util.ProtectedScenes
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 进程冻结探针（2026-12-03，替代原计划的"10 秒恢复闹钟链"）。
 *
 * 背景：vivo 未"允许后台高耗电"时，无障碍被 i管家移除后约 5 秒进程即被冻结，
 * 看门狗/保活轮询全部停摆；系统不提供查询该开关的接口，只能从行为上判断。
 *
 * 原理：掉绑空窗期内每秒打一次点，比较相邻两次的 [SystemClock.uptimeMillis]。
 * - 进程被冻结时系统仍在运行，uptime 照常前进，解冻后会看到远大于 1 秒的间隔；
 * - 深度休眠时 uptime 同样停止，不会被误判为冻结（这是不用 elapsedRealtime 的原因）。
 *
 * 同一打点顺带做"换场景即修复"：前台切到非敏感应用的那一秒（判定见 [shouldFixOnSwitch]），
 * 立即调用 [ServiceWatchdog.fixOnSceneExit]，不必等保活轮询的 8 秒周期或退避档位。
 *
 * 只在空窗期运行（无障碍恢复或超时即退出），平时零开销。
 */
object FreezeProbe {
    private const val TICK_MS = 1_000L // 打点间隔
    // 2026-12-03 真机：一次冻结仅持续 3.36 秒，原 4 秒阈值靠打点相位碰巧命中；正常抖动为毫秒级
    internal const val FROZEN_GAP_MS = 2_500L // 超过即判定疑似冻结
    private const val MAX_PROBE_MS = 300_000L // 单次空窗上限（覆盖较长的银行/支付操作）
    private const val NOTIFY_ID = 2004 // 冻结提醒通知 ID（2001 看门狗 / 2003 监听健康已占用）
    private const val NOTIFY_MIN_INTERVAL_MS = 24 * 60 * 60 * 1000L // 提醒 24 小时最多一次
    private const val PREFS = "freeze_probe"
    private const val KEY_LAST_NOTIFY = "last_notify_at"
    const val MANUAL_KEY = "bg_power" // 体检页"后台高耗电"手动确认键

    private val running = AtomicBoolean(false) // 重入闸门：连续掉绑只跑一个探针

    /** 纯函数：两次打点间隔是否说明进程被冻结过（单测覆盖）。 */
    internal fun isFrozenGap(prevUptime: Long, nowUptime: Long): Boolean =
        nowUptime - prevUptime > FROZEN_GAP_MS

    /**
     * 纯函数：前台从 [prev] 切到 [now] 时是否立即写回（单测覆盖）。
     *
     * 旧逻辑：只在离开静态敏感清单时写回。
     * 新逻辑（[sceneSwitch]，2026-12-04）：i管家只在监控应用/支付应用处于前台时移除小狐，
     * 换到任一非敏感应用即说明触发条件已消失，立即写回；同一应用内仍走原退避，避免反复对抗。
     */
    internal fun shouldFixOnSwitch(prev: String?, now: String?, sceneSwitch: Boolean): Boolean {
        if (ProtectedScenes.isProtected(now)) return false
        if (ProtectedScenes.isProtected(prev)) return true
        return sceneSwitch && now != null && now != prev
    }

    /** 无障碍掉绑时调用；在应用级作用域运行，不随服务作用域取消。 */
    fun start(context: Context) {
        if (!running.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        App.get().appScope.launch {
            try {
                val begin = SystemClock.uptimeMillis()
                var prev = begin
                var frozenReported = false // 一次空窗只报一次冻结
                var lastPkg = foreground(appContext)
                while (SkipAccessibilityService.instance == null && prev - begin < MAX_PROBE_MS) {
                    delay(TICK_MS)
                    val now = SystemClock.uptimeMillis()
                    if (!frozenReported && isFrozenGap(prev, now)) {
                        frozenReported = true
                        onFrozen(appContext, now - prev)
                    }
                    prev = now
                    val pkg = foreground(appContext)
                    val sceneSwitch = RecoveryFlags.sceneSwitch
                    if (shouldFixOnSwitch(lastPkg, pkg, sceneSwitch)) { // 触发场景已消失：立即写回
                        ServiceWatchdog.fixOnSceneExit(appContext, from = lastPkg, to = pkg, resetBackoff = sceneSwitch)
                        prev = SystemClock.uptimeMillis() // 修复最多等 2 秒确认，重置起点避免误判冻结
                    }
                    lastPkg = pkg
                }
            } finally {
                running.set(false)
            }
        }
    }

    private fun foreground(context: Context): String? =
        runCatching { ForegroundResolver.lastForeground(context) }.getOrNull()

    /** 疑似冻结：记日志；vivo 上撤销"后台高耗电"手动确认并提醒用户。 */
    private suspend fun onFrozen(context: Context, gapMs: Long) {
        Logger.w("event=process_frozen_suspect gap=$gapMs")
        if (!OemSettingsIntents.isVivo()) return // 其他品牌没有对应体检项，只留日志供诊断
        val settings = App.get().settings
        // 用户勾过"我已设置"但实际仍被冻结 → 撤销确认，让体检页重新变黄
        runCatching { settings.setKeepAliveManualConfirmed(MANUAL_KEY, false) }
            .onFailure { Logger.d("撤销后台高耗电确认失败", it) }
        notifyThrottled(context)
    }

    private fun notifyThrottled(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_NOTIFY, 0L) < NOTIFY_MIN_INTERVAL_MS) return
        prefs.edit().putLong(KEY_LAST_NOTIFY, now).apply()
        val open = PendingIntent.getActivity(
            context,
            NOTIFY_ID,
            Intent(context, KeepAliveGuideActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = "无障碍断开后小狐被系统冻结，无法自动恢复。请在 设置 → 电池 → 后台耗电管理 中把小狐设为「允许后台耗电」。"
        val notification = NotificationCompat.Builder(context, App.CHANNEL_WATCHDOG)
            .setContentTitle("小狐被系统冻结")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFY_ID, notification) }
            .onFailure { Logger.w("冻结提醒通知发送失败", it) } // 无通知权限时仅留日志
    }
}
