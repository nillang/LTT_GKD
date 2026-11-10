package com.ltt.gkd.notification.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenerHealthMonitorTest {

    private val now = 1_000_000L

    private fun input(
        enabled: Boolean = true,
        instance: Boolean = true,
        probe: Boolean = true,
        attempts: Int = 0,
        nextRebindAt: Long = 0L
    ) = HealthInput(enabled, instance, probe, attempts, nextRebindAt, now)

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
    fun `alerts after max attempts even if still unbound`() {
        val d = ListenerHealthMonitor.evaluate(
            input(instance = false, attempts = ListenerHealthMonitor.MAX_ATTEMPTS)
        )
        assertEquals(HealthAction.ALERT, d.action)
        assertEquals(now + ListenerHealthMonitor.ALERT_RECHECK_MS, d.nextCheckAt)
    }

    @Test
    fun `alert reason distinguishes probe failure`() {
        val d = ListenerHealthMonitor.evaluate(
            input(instance = true, probe = false, attempts = ListenerHealthMonitor.MAX_ATTEMPTS)
        )
        assertEquals(HealthAction.ALERT, d.action)
        assertEquals("probe_failed", d.reason)
    }

    @Test
    fun `attempts above max do not rebind again`() {
        val d = ListenerHealthMonitor.evaluate(
            input(instance = false, attempts = 100)
        )
        assertEquals(HealthAction.ALERT, d.action)
        assertEquals(100, d.attempt)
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
