package com.ltt.gkd.notification.health

import android.content.ComponentName
import android.content.Context
import com.ltt.gkd.notification.service.FoxNotificationListener
import com.ltt.gkd.service.A11yFixer
import com.ltt.gkd.util.Logger
import com.ltt.gkd.util.SecureSettingsList
import kotlinx.coroutines.delay

/**
 * 通知监听程序化自恢复（§5.64）。
 *
 * 真机实证（vivo V2618A）：`FORCE STOP` 后系统"已授权"列表仍含本包，
 * 但 Live listeners 为空，`requestRebind` 连试 5563 次全部失败——系统不会再回调绑定。
 * 恢复手段按可靠性排序：
 * 1. Shizuku 执行 `cmd notification disallow/allow_listener`（实测可立即绑定）；
 * 2. WRITE_SECURE_SETTINGS 改写授权列表（部分 ROM 只改列表不重绑，作为兜底）；
 * 3. 无特权通道时静默跳过，由告警引导用户手动开关一次。
 */
object ListenerFixer {

    /** 两次授权列表写入之间的延时（毫秒）：太短系统不处理变化。 */
    private const val REBIND_DELAY_MS = 500L

    /** Shizuku disallow→allow 之间的延时（毫秒）：给 NotificationManagerService 处理解绑。 */
    private const val SHELL_REBIND_DELAY_MS = 300L

    /** 最小重试间隔：重绑会短暂打断监听，30 分钟内不重复操作。 */
    private const val MIN_INTERVAL_MS = 30 * 60 * 1000L

    /** 冷却时间持久化（进程被杀重建后仍需生效）。 */
    private const val PREFS_NAME = "listener_fixer_state"
    private const val KEY_LAST_FIX_AT = "last_fix_at"

    /** 系统授权列表的 Secure 键（compileSdk 未暴露同名常量，使用系统定义字符串）。 */
    private const val KEY_ENABLED_LISTENERS = "enabled_notification_listeners"

    /** 是否具备程序化自恢复能力（Shizuku 或 WRITE_SECURE_SETTINGS）。 */
    fun canFix(context: Context): Boolean =
        A11yFixer.isShizukuAvailable() || A11yFixer.hasSecureSettingsPermission(context)

    /**
     * 用户主动触发的强制重绑：跳过 30 分钟冷却。
     *
     * 冷却只用于自动路径（告警/闹钟/保活轮询）防刷；用户在健康页手动点击是明确意图，
     * 且重绑约 1 秒即可完成，不存在频繁打扰风险。
     *
     * @return null 表示无特权通道可用（调用方退回 requestRebind）
     */
    suspend fun forceFix(context: Context, trigger: String): Boolean? {
        if (!canFix(context)) return null // 无通道
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_LAST_FIX_AT).apply() // 清冷却
        return fix(context, trigger)
    }

    /**
     * 强制系统重新绑定通知监听。
     *
     * @param trigger 触发来源（告警/闹钟/保活轮询），仅用于日志归因
     * @return true 表示已执行某种恢复动作（绑定恢复为异步）
     */
    suspend fun fix(context: Context, trigger: String): Boolean {
        if (!canFix(context)) { // 两条特权通道都不可用
            Logger.d("event=listener_fix result=skip reason=no_privilege trigger=$trigger")
            return false
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) // 冷却持久化
        val now = System.currentTimeMillis() // 当前时间
        if (now - prefs.getLong(KEY_LAST_FIX_AT, 0L) < MIN_INTERVAL_MS) { // 冷却中
            Logger.d("event=listener_fix result=skip reason=cooldown trigger=$trigger")
            return false
        }
        prefs.edit().putLong(KEY_LAST_FIX_AT, now).apply() // 先占冷却，避免并发重复操作

        val target = ComponentName(context, FoxNotificationListener::class.java)
            .flattenToString() // 系统存储格式：包名/类名

        // 首选 Shizuku：cmd notification 是已在本机验证能真正触发绑定的方式
        if (A11yFixer.isShizukuAvailable()) {
            val denied = A11yFixer.runShellCommand(context, "cmd notification disallow_listener $target")
            delay(SHELL_REBIND_DELAY_MS) // 等待系统处理解绑
            val allowed = A11yFixer.runShellCommand(context, "cmd notification allow_listener $target")
            Logger.i(
                "event=listener_fix path=shizuku trigger=$trigger disallow=$denied allow=$allowed"
            )
            if (allowed == 0) { // 命令执行成功（绑定异步完成）
                scheduleVerify(context)
                return true
            }
            Logger.w("event=listener_fix path=shizuku result=fail trigger=$trigger fallback=secure_settings")
        }

        // 兜底：改写授权列表（需要 WRITE_SECURE_SETTINGS）
        if (!A11yFixer.hasSecureSettingsPermission(context)) {
            Logger.d("event=listener_fix result=skip reason=no_secure_settings trigger=$trigger")
            return false
        }
        return runCatching {
            val wasPresent = SecureSettingsList.removeThenAdd(
                context,
                KEY_ENABLED_LISTENERS,
                target,
                REBIND_DELAY_MS
            )
            Logger.i(
                "event=listener_fix path=${if (wasPresent) "B" else "A"} trigger=$trigger action=requested"
            )
            scheduleVerify(context)
            true
        }.onFailure { Logger.w("event=listener_fix result=fail trigger=$trigger", it) }
            .getOrDefault(false)
    }

    /** 重绑是异步的：20 秒后补一次检查，尽快确认结果并恢复周期调度。 */
    private fun scheduleVerify(context: Context) {
        ListenerHealthScheduler.schedule(context, System.currentTimeMillis() + 20_000L)
    }
}
