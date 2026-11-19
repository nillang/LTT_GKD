package com.ltt.gkd.notification.health

/** 决策动作；调度与告警由协调器执行，本状态机不触碰 Android API，便于纯 JVM 单测。 */
enum class HealthAction {
    HEALTHY,  // 已启用且探针可用
    WAIT,  // 处于退避窗口，等下一次检查
    REBIND,  // 到达重试时间，应请求系统重绑
    // 重试次数用尽：告警 + 继续低频重绑。**不是终态**——历史缺陷是这里只告警不重绑，
    // 而计数仅在系统绑定成功后才清零，形成"不绑定→不清零→永不重绑"的闭环死锁
    ALERT,
    DISABLED  // 系统授权列表不含本应用，重绑无意义
}

data class HealthInput(
    val enabled: Boolean,
    val instancePresent: Boolean,
    val probeOk: Boolean,
    val attempts: Int,
    val nextRebindAt: Long,
    val now: Long,
    /**
     * 本轮退避计数的起算时间（0 = 尚未起算）。
     *
     * 为什么不复用 lastDisconnectedAt：重启后监听若从未绑定成功，系统不会回调
     * onListenerDisconnected，该字段可能是 0 或上一轮的陈旧值，用它做衰减判定不可靠。
     */
    val attemptsWindowStartAt: Long = 0L,
    /** 连续"已启用但实例不存在"的检查次数；见 [ListenerHealthStore.recordUnbound]。 */
    val unboundStreak: Int = 0
)

data class HealthDecision(
    val action: HealthAction,
    val reason: String,
    val attempt: Int,
    val nextCheckAt: Long,
    /**
     * 本次是否仍要请求系统重绑。
     *
     * ALERT 分支同样为 true：告警只是"叫用户来救"，不代表程序自己放弃自救。
     */
    val shouldRebind: Boolean = false,
    /**
     * 是否需要把持久化的退避计数归零并重新起算。
     *
     * 仅在"计数已超衰减窗口"的那一次决策为 true，避免每轮检查都写盘。
     */
    val decayAttempts: Boolean = false
)

/**
 * 监听健康状态机。
 *
 * 关键判据是“系统已启用”与“Binder 探针可用”双条件，而不是进程里的实例引用：
 * 实例在 onListenerDisconnected 后可能残留（历史缺陷），仅凭 instance 会把已解绑的监听判为健康。
 * 退避序列 30s/2m/10m/30m/30m：前两次快速抢占系统恢复窗口，后三次避免无意义唤醒。
 *
 * 序列跑完后进入 ALERT：告警用户 + **仍以 30 分钟间隔继续重绑**，并在计数超过
 * [ATTEMPTS_DECAY_MS] 后归零重跑序列。历史上这里只告警不重绑，且计数仅在系统绑定
 * 成功后才清零，构成"不绑定→不清零→永不重绑"的闭环死锁（真机实测掉线近 24 小时未恢复）。
 */
object ListenerHealthMonitor {

    const val MAX_ATTEMPTS = 5
    const val PERIODIC_CHECK_MS = 5 * 60 * 1000L  // 健康时每 5 分钟探活：进程被杀后最长 5 分钟内可拉起并重绑
    const val ALERT_RECHECK_MS = 30 * 60 * 1000L

    /**
     * 退避计数衰减窗口：超过后计数归零，重新走一轮完整退避序列。
     *
     * 取值必须显著大于 [totalBackoffMs]（72.5 分钟），否则第一轮序列尚未跑完就被归零，
     * ALERT 分支永不可达、用户永远收不到告警。取 6 小时约有 5 倍余量。
     * 语义：掉线超 6 小时说明系统侧不会自动恢复，但 ColorOS 存在"重启后延迟很久才愿意
     * 重新绑定"的场景，此时重新跑一轮快速抢占序列仍然值得。
     */
    const val ATTEMPTS_DECAY_MS = 6 * 60 * 60 * 1000L

    private val BACKOFF_MS = longArrayOf(30_000L, 120_000L, 600_000L, 1_800_000L, 1_800_000L)

    /**
     * 判定 FORCE_STOPPED_SUSPECT 需要连续出现的"已启用但未绑定"次数。
     *
     * 10 次按退避节奏（30s→2m→10m）约 10 分钟内即可达成；阈值过小会把系统重绑竞态
     * 误判为冻结，过大则告警来得太晚（11-15 实测掉线 14 小时无人察觉）。
     */
    const val FORCE_STOP_STREAK = 10

    /** FORCE STOP 怀疑态的重试序列：30s → 2m → 5m → 15m 封顶（requestRebind 已证伪，不再高频唤醒）。 */
    private val FORCE_STOP_BACKOFF_MS = longArrayOf(30_000L, 120_000L, 300_000L, 900_000L)

    fun backoffFor(attempt: Int): Long = BACKOFF_MS[attempt.coerceIn(0, BACKOFF_MS.lastIndex)]

    /** 怀疑态按连续次数取退避；超过末尾固定 15 分钟。 */
    fun forceStopBackoffFor(streakIndex: Int): Long =
        FORCE_STOP_BACKOFF_MS[streakIndex.coerceIn(0, FORCE_STOP_BACKOFF_MS.lastIndex)]

    /** 退避序列累计时长；与 [ATTEMPTS_DECAY_MS] 的相对关系是衰减窗口取值的硬约束。 */
    fun totalBackoffMs(): Long = BACKOFF_MS.sum()

    /**
     * 计数是否已超衰减窗口。
     *
     * 两个前置条件缺一不可：attempts > 0（没在退避中就不需要衰减）、
     * windowStartAt > 0（0 表示本轮尚未起算，无从判断经过多久）。
     */
    fun shouldDecay(input: HealthInput): Boolean =
        input.attempts > 0 &&
            input.attemptsWindowStartAt > 0L &&
            input.now - input.attemptsWindowStartAt > ATTEMPTS_DECAY_MS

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
        // 衰减后计数视为 0：本轮重新走完整退避序列（前两次快速抢占系统恢复窗口）
        val decay = shouldDecay(input)
        val attempts = if (decay) 0 else input.attempts
        val reason = if (input.instancePresent) "probe_failed" else "unbound"

        // 连续 N 次"已启用但实例不存在"= 极可能是厂商 FORCE STOP（系统 enabled 列表仍含本包，
        // requestRebind 永远失败）。保留 ALERT 语义（告警 + 低频重绑），但改用 15 分钟封顶的
        // 怀疑态退避，避免继续以 30 秒频率空转唤醒。
        if (!input.instancePresent && input.unboundStreak >= FORCE_STOP_STREAK) {
            return HealthDecision(
                action = HealthAction.ALERT,
                reason = "force_stopped",
                attempt = input.attempts,
                nextCheckAt = input.now + forceStopBackoffFor(input.unboundStreak - FORCE_STOP_STREAK),
                shouldRebind = true,
                decayAttempts = false
            )
        }

        if (attempts >= MAX_ATTEMPTS) {
            // 能进入本分支说明 decay 为 false（衰减会把计数归零，从而走下面的 REBIND）
            return HealthDecision(
                action = HealthAction.ALERT,
                reason = reason,
                // 如实返回累计次数（ALERT 期每次重绑仍会 +1），供告警文案与诊断使用；
                // 本字段在 ALERT 期不再表示"退避序列内第几次"，序列语义由 decay 重置后重新计数
                attempt = input.attempts,
                nextCheckAt = input.now + ALERT_RECHECK_MS,
                shouldRebind = true,
                decayAttempts = false
            )
        }
        if (input.now >= input.nextRebindAt) {
            val attempt = attempts + 1
            return HealthDecision(
                action = HealthAction.REBIND,
                reason = reason,
                attempt = attempt,
                nextCheckAt = input.now + backoffFor(attempt - 1),
                shouldRebind = true,
                decayAttempts = decay
            )
        }
        return HealthDecision(
            action = HealthAction.WAIT,
            reason = "backoff",
            attempt = attempts,
            nextCheckAt = input.nextRebindAt,
            decayAttempts = decay
        )
    }
}
