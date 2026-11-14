package com.ltt.gkd.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * KeepAlivePolicy 纯策略单测（R-M14）。
 */
class KeepAlivePolicyTest {

    @Test
    fun `未授权通知使用权时监听视为健康`() {
        assertTrue(KeepAlivePolicy.listenerHealthy(listenerGranted = false, listenerConnected = false))
    }

    @Test
    fun `已授权但未连接时监听不健康`() {
        assertFalse(KeepAlivePolicy.listenerHealthy(listenerGranted = true, listenerConnected = false))
    }

    @Test
    fun `已授权且连接时监听健康`() {
        assertTrue(KeepAlivePolicy.listenerHealthy(listenerGranted = true, listenerConnected = true))
    }

    @Test
    fun `无障碍与监听都健康才允许退场`() {
        assertTrue(KeepAlivePolicy.bothHealthy(true, true, true))
        assertTrue(KeepAlivePolicy.bothHealthy(true, false, false))
    }

    @Test
    fun `无障碍未连接时不允许退场`() {
        assertFalse(KeepAlivePolicy.bothHealthy(false, true, true))
        assertFalse(KeepAlivePolicy.bothHealthy(false, false, false))
    }

    @Test
    fun `连续确认达到阈值才退场`() {
        assertFalse(KeepAlivePolicy.shouldExit(0))
        assertFalse(KeepAlivePolicy.shouldExit(1))
        assertTrue(KeepAlivePolicy.shouldExit(2))
        assertTrue(KeepAlivePolicy.shouldExit(3))
    }

    @Test
    fun `满足条件且过冷却才允许无障碍自修复`() {
        assertTrue(
            KeepAlivePolicy.shouldAttemptA11yFix(
                a11yConnected = false,
                privilegedAvailable = true,
                now = 200_000L,
                lastFixAt = 0L,
                minIntervalMs = 120_000L
            )
        )
    }

    @Test
    fun `冷却期内不重复自修复`() {
        assertFalse(
            KeepAlivePolicy.shouldAttemptA11yFix(
                a11yConnected = false,
                privilegedAvailable = true,
                now = 100_000L,
                lastFixAt = 0L,
                minIntervalMs = 120_000L
            )
        )
    }

    @Test
    fun `无障碍已连接或无特权通道时不自修复`() {
        assertFalse(
            KeepAlivePolicy.shouldAttemptA11yFix(
                a11yConnected = true,
                privilegedAvailable = true,
                now = 200_000L,
                lastFixAt = 0L,
                minIntervalMs = 120_000L
            )
        )
        assertFalse(
            KeepAlivePolicy.shouldAttemptA11yFix(
                a11yConnected = false,
                privilegedAvailable = false,
                now = 200_000L,
                lastFixAt = 0L,
                minIntervalMs = 120_000L
            )
        )
    }

    @Test
    fun `悬浮窗保活默认关闭`() {
        assertFalse(KeepAlivePolicy.overlayEnabled(false))
        assertTrue(KeepAlivePolicy.overlayEnabled(true))
    }
}
