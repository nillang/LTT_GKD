package com.ltt.gkd.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FreezeProbe 间隔判定单测：只有明显超出打点周期的间隔才算冻结。
 */
class FreezeProbeTest {

    @Test
    fun `正常 1 秒打点不算冻结`() {
        assertFalse(FreezeProbe.isFrozenGap(prevUptime = 10_000L, nowUptime = 11_000L))
    }

    @Test
    fun `调度抖动到阈值边界不算冻结`() {
        assertFalse(FreezeProbe.isFrozenGap(10_000L, 10_000L + FreezeProbe.FROZEN_GAP_MS))
    }

    @Test
    fun `超过阈值判定为冻结`() {
        assertTrue(FreezeProbe.isFrozenGap(10_000L, 10_000L + FreezeProbe.FROZEN_GAP_MS + 1))
    }

    @Test
    fun `实测冻结约 5 秒判定为冻结`() {
        assertTrue(FreezeProbe.isFrozenGap(10_000L, 16_500L))
    }

    @Test
    fun `实测最短冻结 3_36 秒也能判定`() {
        // 2026-12-03 真机：am_app_frozen 14:42:44.590 → am_app_unfrozen 14:42:47.954
        assertTrue(FreezeProbe.isFrozenGap(10_000L, 13_360L))
    }

    @Test
    fun `打点轻微延迟 1_5 秒不算冻结`() {
        assertFalse(FreezeProbe.isFrozenGap(10_000L, 11_500L))
    }
}
