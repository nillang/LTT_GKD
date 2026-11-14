package com.ltt.gkd.notification.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenerHealthMonitorTest {

    /**
     * 时间基线必须远大于 [ListenerHealthMonitor.ATTEMPTS_DECAY_MS]（6 小时）。
     *
     * 若沿用 1_000_000L 这类小值，`now - DECAY` 会算出负数，被 `shouldDecay` 的
     * `attemptsWindowStartAt > 0` 守卫拦掉，衰减用例将永远构造不出目标场景。
     */
    private val now = 1_800_000_000_000L

    private fun input(
        enabled: Boolean = true,
        instance: Boolean = true,
        probe: Boolean = true,
        attempts: Int = 0,
        nextRebindAt: Long = 0L,
        windowStart: Long = 0L
    ) = HealthInput(enabled, instance, probe, attempts, nextRebindAt, now, windowStart)

    @Test
    fun `healthy when enabled and probe ok`() {
        val d = ListenerHealthMonitor.evaluate(input())
        assertEquals(HealthAction.HEALTHY, d.action)
        assertEquals(0, d.attempt)
        assertEquals(now + ListenerHealthMonitor.PERIODIC_CHECK_MS, d.nextCheckAt)
    }

    @Test
    fun `disabled when package not enabled`() {
        val d = ListenerHealthMonitor.evaluate(input(enabled = false))
        assertEquals(HealthAction.DISABLED, d.action)
        assertEquals("disabled", d.reason)
    }

    @Test
    fun `stale instance with failed probe must not be healthy`() {
        val d = ListenerHealthMonitor.evaluate(input(instance = true, probe = false))
        assertEquals(HealthAction.REBIND, d.action)
        assertEquals("probe_failed", d.reason)
    }

    @Test
    fun `no instance triggers rebind with first backoff`() {
        val d = ListenerHealthMonitor.evaluate(input(instance = false))
        assertEquals(HealthAction.REBIND, d.action)
        assertEquals(1, d.attempt)
        assertEquals(now + 30_000L, d.nextCheckAt)
    }

    @Test
    fun `waits until next rebind time`() {
        val d = ListenerHealthMonitor.evaluate(
            input(instance = false, attempts = 1, nextRebindAt = now + 60_000L)
        )
        assertEquals(HealthAction.WAIT, d.action)
        assertEquals(now + 60_000L, d.nextCheckAt)
    }

    @Test
    fun `backoff sequence is 30s 2m 10m 30m 30m`() {
        assertEquals(30_000L, ListenerHealthMonitor.backoffFor(0))
        assertEquals(120_000L, ListenerHealthMonitor.backoffFor(1))
        assertEquals(600_000L, ListenerHealthMonitor.backoffFor(2))
        assertEquals(1_800_000L, ListenerHealthMonitor.backoffFor(3))
        assertEquals(1_800_000L, ListenerHealthMonitor.backoffFor(4))
    }

    @Test
    fun `second attempt uses 2m backoff`() {
        val d = ListenerHealthMonitor.evaluate(
            input(instance = false, attempts = 1, nextRebindAt = now)
        )
        assertEquals(HealthAction.REBIND, d.action)
        assertEquals(2, d.attempt)
        assertEquals(now + 120_000L, d.nextCheckAt)
    }

    @Test
    fun `alerts after max attempts but still rebinds`() {
        val d = ListenerHealthMonitor.evaluate(
            input(instance = false, attempts = ListenerHealthMonitor.MAX_ATTEMPTS)
        )
        assertEquals(HealthAction.ALERT, d.action)
        assertEquals(now + ListenerHealthMonitor.ALERT_RECHECK_MS, d.nextCheckAt)
        assertTrue(
            "ALERT 不是终态：告警之外必须继续重绑，否则掉线后永久失去自救能力",
            d.shouldRebind
        )
    }

    @Test
    fun `alert reason distinguishes probe failure`() {
        val d = ListenerHealthMonitor.evaluate(
            input(instance = true, probe = false, attempts = ListenerHealthMonitor.MAX_ATTEMPTS)
        )
        assertEquals(HealthAction.ALERT, d.action)
        assertEquals("probe_failed", d.reason)
    }

    /**
     * 反转历史用例 `attempts above max do not rebind again`。
     *
     * 原断言把"耗尽后放弃自救"固化为预期，而 attempts 的清零路径只有
     * recordConnected 与 HEALTHY 分支——两者都要求系统已绑定，构成闭环死锁：
     * 不绑定→不清零→永不重绑。真机实测掉线近 24 小时未恢复即由此导致。
     */
    @Test
    fun `attempts above max still rebind at low frequency`() {
        val d = ListenerHealthMonitor.evaluate(
            input(instance = false, attempts = 100)
        )
        assertEquals(HealthAction.ALERT, d.action)
        assertTrue("即使累计次数远超上限也必须继续低频重绑", d.shouldRebind)
        assertEquals("次数如实反映累计值，供告警文案与诊断使用", 100, d.attempt)
        assertEquals(
            "低频重绑必须沿用 30 分钟间隔，不得压缩成快速复查",
            now + ListenerHealthMonitor.ALERT_RECHECK_MS,
            d.nextCheckAt
        )
        assertTrue("未超衰减窗口时不应复位计数", !d.decayAttempts)
    }

    @Test
    fun `rebind action requests rebind`() {
        val d = ListenerHealthMonitor.evaluate(input(instance = false))
        assertTrue("REBIND 分支必须标记需要重绑", d.shouldRebind)
    }

    @Test
    fun `healthy and disabled do not rebind`() {
        assertTrue(!ListenerHealthMonitor.evaluate(input()).shouldRebind)
        assertTrue(!ListenerHealthMonitor.evaluate(input(enabled = false)).shouldRebind)
        assertTrue(
            "退避期内的 WAIT 不应触发重绑，否则退避序列失去意义",
            !ListenerHealthMonitor.evaluate(
                input(instance = false, attempts = 1, nextRebindAt = now + 60_000L)
            ).shouldRebind
        )
    }

    // -------- 计数衰减 --------

    @Test
    fun `decay window is far longer than total backoff`() {
        assertTrue(
            "衰减窗口必须显著大于退避序列累计时长，否则序列未跑完就被复位，ALERT 永不可达、用户收不到告警",
            ListenerHealthMonitor.ATTEMPTS_DECAY_MS > ListenerHealthMonitor.totalBackoffMs() * 4
        )
    }

    @Test
    fun `exhausted attempts decay back to fast sequence after window`() {
        val d = ListenerHealthMonitor.evaluate(
            input(
                instance = false,
                attempts = ListenerHealthMonitor.MAX_ATTEMPTS,
                windowStart = now - ListenerHealthMonitor.ATTEMPTS_DECAY_MS - 1_000L
            )
        )
        assertEquals("复位后应重新走退避序列而非继续 ALERT", HealthAction.REBIND, d.action)
        assertEquals("复位后从第一次重跑，抢占 ColorOS 延迟恢复窗口", 1, d.attempt)
        assertEquals(now + 30_000L, d.nextCheckAt)
        assertTrue("必须通知协调器复位持久化计数与锚点", d.decayAttempts)
    }

    @Test
    fun `no decay before window elapses`() {
        val d = ListenerHealthMonitor.evaluate(
            input(
                instance = false,
                attempts = ListenerHealthMonitor.MAX_ATTEMPTS,
                windowStart = now - ListenerHealthMonitor.ATTEMPTS_DECAY_MS + 60_000L
            )
        )
        assertEquals("窗口内不得提前复位，否则永远发不出告警", HealthAction.ALERT, d.action)
        assertTrue(!d.decayAttempts)
    }

    @Test
    fun `decay requires a started window`() {
        // 重启后监听从未绑定成功时不会有断连回调，锚点为 0，此时不得凭空判定衰减
        val d = ListenerHealthMonitor.evaluate(
            input(instance = false, attempts = ListenerHealthMonitor.MAX_ATTEMPTS, windowStart = 0L)
        )
        assertEquals(HealthAction.ALERT, d.action)
        assertTrue("锚点未起算时不得衰减，否则计数永远无法累积到告警", !d.decayAttempts)
    }

    @Test
    fun `decay also applies while waiting in backoff`() {
        val d = ListenerHealthMonitor.evaluate(
            input(
                instance = false,
                attempts = 2,
                nextRebindAt = now + 60_000L,
                windowStart = now - ListenerHealthMonitor.ATTEMPTS_DECAY_MS - 1_000L
            )
        )
        assertEquals(HealthAction.WAIT, d.action)
        assertTrue("退避期内超窗也要复位，使到点的那次检查重新走快速序列", d.decayAttempts)
    }

    @Test
    fun `decay is not requested when nothing to decay`() {
        val d = ListenerHealthMonitor.evaluate(
            input(instance = false, attempts = 0, windowStart = now - 999_999_999L)
        )
        assertEquals(HealthAction.REBIND, d.action)
        assertTrue("计数为 0 时无需复位，避免每轮检查都写盘", !d.decayAttempts)
    }

    @Test
    fun `backoff clamps out of range attempts`() {
        assertEquals(30_000L, ListenerHealthMonitor.backoffFor(-1))
        assertEquals(1_800_000L, ListenerHealthMonitor.backoffFor(999))
    }

    @Test
    fun `disabled has lower priority than stale instance`() {
        val d = ListenerHealthMonitor.evaluate(
            input(enabled = false, instance = true, probe = false, attempts = 2, nextRebindAt = now)
        )
        assertEquals(HealthAction.DISABLED, d.action)
        assertTrue(d.nextCheckAt > now)
    }
}
