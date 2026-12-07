package com.ltt.gkd.service

import com.ltt.gkd.service.A11yRecovery.Decision
import com.ltt.gkd.service.A11yRecovery.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 统一恢复协调者（重构 P1，2026-12-04）：所有入口只发信号，由一处决定"是否写、何时写"。
 */
class A11yRecoveryTest {

    @Test
    fun `已连接时任何入口都不修复`() {
        Trigger.entries.forEach {
            assertEquals(Decision.CONNECTED, A11yRecovery.decide(it, connected = true, privileged = true, throttleOk = true))
        }
    }

    @Test
    fun `无特权通道不修复`() {
        Trigger.entries.forEach {
            assertEquals(Decision.NO_PRIVILEGE, A11yRecovery.decide(it, connected = false, privileged = false, throttleOk = true))
        }
    }

    @Test
    fun `掉绑与轮询受最小间隔节流`() {
        assertEquals(Decision.THROTTLED, A11yRecovery.decide(Trigger.UNBIND, false, true, throttleOk = false))
        assertEquals(Decision.THROTTLED, A11yRecovery.decide(Trigger.POLL, false, true, throttleOk = false))
    }

    @Test
    fun `换场景与用户点击不受节流`() {
        // 换场景：敏感场景内被门控跳过的尝试并未写入，不应让用户再等一整轮（2026-12-03 真机）
        assertEquals(Decision.FIX, A11yRecovery.decide(Trigger.SCENE_EXIT, false, true, throttleOk = false))
        assertEquals(Decision.FIX, A11yRecovery.decide(Trigger.USER, false, true, throttleOk = false))
    }

    @Test
    fun `只有换场景清零退避`() {
        assertTrue(Trigger.SCENE_EXIT.resetBackoff)
        assertFalse(Trigger.UNBIND.resetBackoff)
        assertFalse(Trigger.POLL.resetBackoff)
        assertFalse(Trigger.USER.resetBackoff)
    }

    /** 2026-12-07：学会场景跳过后的快速重试不能落在节流窗口内，否则白等一轮轮询。 */
    @Test
    fun `学会场景重试间隔大于节流窗口`() {
        assertTrue(A11yRecovery.LEARNED_RETRY_MS > A11yRecovery.MIN_INTERVAL_MS)
        // 跳过 2 次后安全阀写回：最坏约 2 个重试间隔，应明显短于原先约 45 秒
        assertTrue(2 * A11yRecovery.LEARNED_RETRY_MS <= 20_000L)
    }
}
