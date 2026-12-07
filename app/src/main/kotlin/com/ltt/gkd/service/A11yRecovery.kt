package com.ltt.gkd.service

import android.content.Context
import android.os.SystemClock
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * 无障碍恢复协调者（重构 P1，2026-12-04）。
 *
 * 原先 onUnbind、换场景、看门狗轮询、闹钟、一键恢复各自判断权限/节流/退避并各写一种日志。
 * 现在入口只发信号（[Trigger]），由这里统一决定：
 * - 已连接 → 不动；无特权通道 → 交给告警路径；
 * - 掉绑/轮询受 [MIN_INTERVAL_MS] 节流（持久化 CAS，防多入口同一轮重复写）；换场景/用户点击不受节流；
 * - 换场景清零 [A11yFixer] 的退避档位（退避只针对同一场景内反复被移除）；
 * - 写设置后等待真实重绑并输出一条 `event=a11y_recover` 日志。
 * 敏感场景门控、路径 A/B 分流、自适应退避仍在 [A11yFixer] 内。
 */
object A11yRecovery {

    /** 恢复信号来源。 */
    enum class Trigger(val throttled: Boolean, val resetBackoff: Boolean) {
        /** onUnbind 当场（零延迟信号）。 */
        UNBIND(throttled = true, resetBackoff = false),
        /** 前台换到非敏感应用（FreezeProbe）。 */
        SCENE_EXIT(throttled = false, resetBackoff = true),
        /** 看门狗 Worker / 闹钟 / 保活服务 / 启动检查。 */
        POLL(throttled = true, resetBackoff = false),
        /** 用户点击告警通知上的"一键恢复"。 */
        USER(throttled = false, resetBackoff = false)
    }

    enum class Decision { CONNECTED, NO_PRIVILEGE, THROTTLED, FIX }

    /** 纯决策（单测覆盖）。 */
    internal fun decide(trigger: Trigger, connected: Boolean, privileged: Boolean, throttleOk: Boolean): Decision = when {
        connected -> Decision.CONNECTED
        !privileged -> Decision.NO_PRIVILEGE
        trigger.throttled && !throttleOk -> Decision.THROTTLED
        else -> Decision.FIX
    }

    /**
     * 掉绑/轮询的最小间隔：只防"同一轮多处调用重复触发"；真正的防刷由 A11yFixer 的自适应退避负责
     * （2026-11-19：2 分钟 → 8 秒，敏感场景结束后最坏 6 分钟才恢复的问题）。
     */
    internal const val MIN_INTERVAL_MS = 8_000L

    /**
     * 学会场景内被门控跳过后的重试间隔（2026-12-07）。原先要等看门狗下一轮（真机约 30 秒）再加两次跳过，
     * 微信里平均 30~45 秒才写回；改为短延时重试，最坏约 17 秒到安全阀。须大于 [MIN_INTERVAL_MS]。
     */
    internal const val LEARNED_RETRY_MS = 8_500L

    /** 待执行的学会场景重试（只保留一个）。 */
    @Volatile private var retryJob: Job? = null

    /** 写设置后等待真实重绑的上限（对齐 GKD awaitA11yBinding；真机写入后 13~47ms 即重绑）。 */
    private const val CONFIRM_TIMEOUT_MS = 2_000L

    private const val PREFS_NAME = "watchdog_state" // 沿用旧文件名与键，升级后节流状态不丢
    private const val KEY_LAST_FIX_AT = "last_fix_at"

    /** 节流闸门（毫秒时间戳），以持久化值播种 + CAS 占用：进程被杀后仍生效，并发入口不会双写。 */
    private val gate = AtomicLong(0L)

    /** 进程级作用域：onUnbind 时服务作用域已取消，修复不能挂在服务生命周期上。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 非挂起入口（onUnbind 等回调线程使用）。 */
    fun request(context: Context, trigger: Trigger, detail: String = "") {
        val app = context.applicationContext
        scope.launch {
            runCatching { recover(app, trigger, detail) }.onFailure { Logger.w("无障碍恢复异常 trigger=$trigger", it) }
        }
    }

    /**
     * 执行一次恢复。
     *
     * @param detail 附加到日志的上下文（如 `from= to=`）
     * @return 服务是否已连接（含本次修复后确认重绑）
     */
    suspend fun recover(context: Context, trigger: Trigger, detail: String = ""): Boolean {
        val connected = SkipAccessibilityService.instance != null
        val privileged = A11yFixer.hasSecureSettingsPermission(context) || A11yFixer.isShizukuAvailable()
        // 节流只在需要时占位：已连接/无特权时不消耗窗口
        val throttleOk = connected || !privileged || !trigger.throttled || acquire(context, System.currentTimeMillis())
        val decision = decide(trigger, connected, privileged, throttleOk)
        if (decision != Decision.FIX) {
            if (decision != Decision.CONNECTED) Logger.d("event=a11y_recover trigger=$trigger skip=$decision $detail")
            return decision == Decision.CONNECTED
        }
        if (trigger.resetBackoff) A11yFixer.resetBackoff(context)
        val startedAt = SystemClock.elapsedRealtime()
        val executed = A11yFixer.fixA11yService(context) // 内部：敏感场景门控 + 退避 + 路径 A/B
        val ok = executed && awaitConnected(startedAt)
        Logger.i(
            "event=a11y_recover trigger=$trigger $detail executed=$executed connected=$ok " +
                "cost=${SystemClock.elapsedRealtime() - startedAt}"
        )
        if (!executed && A11yFixer.consumeLearnedSceneSkip()) scheduleRetry(context)
        return ok
    }

    /** 学会场景内被跳过：短延时后再试一次（已连上或换了场景则自然短路）。 */
    private fun scheduleRetry(context: Context) {
        val app = context.applicationContext
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(LEARNED_RETRY_MS)
            runCatching { recover(app, Trigger.POLL, "retry=learned_scene") }
                .onFailure { Logger.w("学会场景重试异常", it) }
        }
    }

    /** 原子占用一次修复机会。 */
    private fun acquire(context: Context, now: Long): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        gate.compareAndSet(0L, prefs.getLong(KEY_LAST_FIX_AT, 0L))
        while (true) {
            val cur = gate.get()
            if (cur > now) { // 系统时间被回拨：重置，避免永远被节流
                gate.set(now)
                continue
            }
            if (now - cur < MIN_INTERVAL_MS) return false
            if (gate.compareAndSet(cur, now)) {
                prefs.edit().putLong(KEY_LAST_FIX_AT, now).apply()
                return true
            }
        }
    }

    /**
     * 等待服务真正连上：以单调时钟的 [SkipAccessibilityService.lastConnectedAt] 与修复起点比较
     * （`instance != null` 在系统复用实例重绑时会假确认）。
     */
    private suspend fun awaitConnected(startedAtElapsed: Long): Boolean {
        val deadline = startedAtElapsed + CONFIRM_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (SkipAccessibilityService.lastConnectedAt > startedAtElapsed) return true
            delay(50L)
        }
        return SkipAccessibilityService.lastConnectedAt > startedAtElapsed
    }
}
