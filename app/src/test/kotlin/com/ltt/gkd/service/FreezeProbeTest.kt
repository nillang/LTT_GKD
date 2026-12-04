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

    // ---------- 换前台即写回（2026-12-04：i管家按前台应用决定是否移除小狐） ----------

    @Test
    fun `旧逻辑只在离开敏感场景时写回`() {
        assertTrue(FreezeProbe.shouldFixOnSwitch("com.android.settings", "com.bbk.launcher2", sceneSwitch = false))
        assertFalse(FreezeProbe.shouldFixOnSwitch("com.tencent.mm", "com.bbk.launcher2", sceneSwitch = false))
    }

    @Test
    fun `新逻辑换到非监控应用就写回`() {
        // 微信、淘宝等支付应用不在静态清单也会被 i管家移除；离开后立即写回，不等退避
        assertTrue(FreezeProbe.shouldFixOnSwitch("com.tencent.mm", "com.bbk.launcher2", sceneSwitch = true))
        assertTrue(FreezeProbe.shouldFixOnSwitch(null, "com.bbk.launcher2", sceneSwitch = true))
    }

    @Test
    fun `新逻辑同一应用内不写回`() {
        assertFalse(FreezeProbe.shouldFixOnSwitch("com.tencent.mm", "com.tencent.mm", sceneSwitch = true))
    }

    @Test
    fun `新逻辑换到监控应用不写回`() {
        assertFalse(FreezeProbe.shouldFixOnSwitch("com.bbk.launcher2", "com.android.settings", sceneSwitch = true))
    }

    @Test
    fun `新逻辑拿不到前台时只在离开敏感场景后写回`() {
        assertTrue(FreezeProbe.shouldFixOnSwitch("com.android.settings", null, sceneSwitch = true))
        assertFalse(FreezeProbe.shouldFixOnSwitch("com.tencent.mm", null, sceneSwitch = true))
    }
}
