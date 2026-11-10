package com.ltt.gkd.notification.health

/** 决策动作；调度与告警由协调器执行，本状态机不触碰 Android API，便于纯 JVM 单测。 */
enum class HealthAction {
    HEALTHY,  // 已启用且探针可用
    WAIT,  // 处于退避窗口，等下一次检查
    REBIND,  // 到达重试时间，应请求系统重绑
    ALERT,  // 重试次数用尽，应提示用户手动处理
    DISABLED  // 系统授权列表不含本应用，重绑无意义
}

data class HealthInput(
    val enabled: Boolean,
    val instancePresent: Boolean,
    val probeOk: Boolean,
    val attempts: Int,
    val nextRebindAt: Long,
    val now: Long
)

data class HealthDecision(
    val action: HealthAction,
    val reason: String,
    val attempt: Int,
    val nextCheckAt: Long
)

/**
 * 监听健康状态机。
 *
 * 关键判据是“系统已启用”与“Binder 探针可用”双条件，而不是进程里的实例引用：
 * 实例在 onListenerDisconnected 后可能残留（历史缺陷），仅凭 instance 会把已解绑的监听判为健康。
 * 退避序列 30s/2m/10m/30m/30m：前两次快速抢占系统恢复窗口，后三次避免无意义唤醒。
 */
object ListenerHealthMonitor {

    const val MAX_ATTEMPTS = 5
    const val PERIODIC_CHECK_MS = 5 * 60 * 1000L  // 健康时每 5 分钟探活：进程被杀后最长 5 分钟内可拉起并重绑
    const val ALERT_RECHECK_MS = 30 * 60 * 1000L

    private val BACKOFF_MS = longArrayOf(30_000L, 120_000L, 600_000L, 1_800_000L, 1_800_000L)

    fun backoffFor(attempt: Int): Long = BACKOFF_MS[attempt.coerceIn(0, BACKOFF_MS.lastIndex)]

    fun evaluate(input: HealthInput): HealthDecision {
        if (!input.enabled) {
            return HealthDecision(
                action = HealthAction.DISABLED,
                reason = "disabled",
                attempt = input.attempts,
                nextCheckAt = input.now + ALERT_RECHECK_MS
            )
        }
        if (input.instancePresent && input.probeOk) {
            return HealthDecision(
                action = HealthAction.HEALTHY,
                reason = "healthy",
                attempt = 0,
                nextCheckAt = input.now + PERIODIC_CHECK_MS
            )
        }
        if (input.attempts >= MAX_ATTEMPTS) {
            return HealthDecision(
                action = HealthAction.ALERT,
                reason = if (input.instancePresent) "probe_failed" else "unbound",
                attempt = input.attempts,
                nextCheckAt = input.now + ALERT_RECHECK_MS
            )
        }
        if (input.now >= input.nextRebindAt) {
            val attempt = input.attempts + 1
            return HealthDecision(
                action = HealthAction.REBIND,
                reason = if (input.instancePresent) "probe_failed" else "unbound",
                attempt = attempt,
                nextCheckAt = input.now + backoffFor(attempt - 1)
            )
        }
        return HealthDecision(
            action = HealthAction.WAIT,
            reason = "backoff",
            attempt = input.attempts,
            nextCheckAt = input.nextRebindAt
        )
    }
}
