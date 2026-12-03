package com.ltt.gkd.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.ltt.gkd.App
import com.ltt.gkd.notification.health.ListenerHealthCoordinator
import com.ltt.gkd.notification.service.FoxNotificationListener
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 看门狗闹钟接收器（§5.64）：进程被回收后可被系统重新拉起，执行一次轻量自愈。
 *
 * 只做三件事，必须远小于广播超时（后台广播 60 秒）：
 * 1. 续排下次闹钟（先排期，保证链条不断）；
 * 2. 无障碍未连接（无论是否仍在启用列表）/ 通知监听"已启用但未连接"时走特权通道强制重绑；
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
                // 通知管理总开关（审查 P0-#11）：功能关闭后不得再唤醒重绑监听，否则每 15 分钟永续耗电。
                // 读取失败按开启处理：宁可多检查一次，不可漏掉恢复机会（与 Coordinator 口径一致）。
                val featureOn = runCatching { App.get().settings.notificationEnabled.first() }
                    .getOrDefault(true)
                val a11yEnabled = isA11yEnabled(context)
                if (!featureOn) { // 功能已关闭：顺手做一次幂等收尾（撤销常驻告警 + 取消监听闹钟）
                    runCatching { ListenerHealthCoordinator.onFeatureDisabled(context) }
                        .onFailure { Logger.d("看门狗闹钟监听收尾失败", it) }
                }
                // 无障碍自愈是核心功能，闹钟链必须常续——不能因为"当前不在启用列表"就停摆
                // （那正是 vivo 移除后的状态，停下来等于放弃自救）。通知侧是否干活由 featureOn 单独控制。
                WatchdogAlarm.schedule(context) // 先续期，异常也不断链
                if (!a11yEnabled && !featureOn) {
                    Logger.d("event=watchdog_alarm idle reason=all_disabled") // 两项都不需要处理：仅保留心跳
                }
                val uptimeMs = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
                if (uptimeMs >= BIND_GRACE_MS) { // 进程已稳定，实例为空才是真掉绑
                    // 2026-11-30 修正：原条件要求"仍在启用列表"，而 vivo i管家是直接把本服务从列表删除，
                    // 闹钟醒来后永远不修（路径 A 被漏掉）。与 checkOnce 口径对齐：实例不在就修，
                    // 列表含/不含由 A11yFixer 内部分流到路径 B/A（路径 A 自带敏感场景门控与退避）。
                    if (SkipAccessibilityService.instance == null) {
                        Logger.w("event=watchdog_alarm a11y=unbound in_list=$a11yEnabled action=fix")
                        // 收敛到看门狗单一入口（审查 P0-#11）：带 8 秒节流 + 敏感场景门控 + 真实重绑确认
                        ServiceWatchdog.tryAutoFix(context, System.currentTimeMillis())
                    }
                    val listenerGranted = NotificationManagerCompat
                        .getEnabledListenerPackages(context)
                        .contains(context.packageName)
                    if (featureOn && listenerGranted && FoxNotificationListener.instance == null) {
                        Logger.w("event=watchdog_alarm listener=unbound action=check")
                        // 收敛到状态机（审查 P0-#11）：不再直接调 ListenerFixer 绕过总开关与退避
                        ListenerHealthCoordinator.check(context, "watchdog_alarm")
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
