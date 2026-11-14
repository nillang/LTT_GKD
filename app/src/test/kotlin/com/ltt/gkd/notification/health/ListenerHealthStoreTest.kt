package com.ltt.gkd.notification.health

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])  // 固定 SDK：Robolectric 4.13 未提供 targetSdk 35 镜像
class ListenerHealthStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var store: ListenerHealthStore

    @Before
    fun setUp() {
        context.getSharedPreferences("listener_health", Context.MODE_PRIVATE).edit().clear().commit()
        store = ListenerHealthStore.of(context)
    }

    @Test
    fun `defaults are empty`() {
        val s = store.snapshot()
        assertEquals(0L, s.lastConnectedAt)
        assertEquals(0, s.disconnectCount)
        assertEquals("", s.lastReason)
        assertEquals(0, s.rebindAttempts)
    }

    @Test
    fun `connect records heartbeat and clears backoff`() {
        store.recordRebindAttempt(100L, 130L, "requested")
        store.recordConnected(200L)
        val s = store.snapshot()
        assertEquals(200L, s.lastConnectedAt)
        assertEquals(0, s.rebindAttempts)
        assertEquals(0L, s.nextRebindAt)
        assertEquals("connected", s.lastRebindResult)
        assertEquals("锚点必须随连接成功一起归零，否则下一轮掉线不会重新快速抢占", 0L, s.attemptsWindowStartAt)
    }

    @Test
    fun `disconnect increments counter and stores reason`() {
        store.recordDisconnected(100L, DisconnectReason.OEM_FREEZE)
        store.recordDisconnected(200L, DisconnectReason.SYSTEM_UNBIND)
        val s = store.snapshot()
        assertEquals(2, s.disconnectCount)
        assertEquals("system_unbind", s.lastReason)
        assertEquals(200L, s.lastDisconnectedAt)
    }

    @Test
    fun `rebind attempt increments and schedules next`() {
        store.recordRebindAttempt(100L, 130L, "requested")
        store.recordRebindAttempt(200L, 320L, "request_failed")
        val s = store.snapshot()
        assertEquals(2, s.rebindAttempts)
        assertEquals(320L, s.nextRebindAt)
        assertEquals("request_failed", s.lastRebindResult)
    }

    @Test
    fun `decay window starts on first attempt and is not overwritten`() {
        store.recordRebindAttempt(100L, 130L, "requested")
        store.recordRebindAttempt(200L, 320L, "requested")
        store.recordRebindAttempt(300L, 900L, "requested")
        assertEquals(
            "锚点只在首次重绑时起算，覆盖会让衰减窗口每轮重新计算、永远不触发",
            100L,
            store.snapshot().attemptsWindowStartAt
        )
    }

    @Test
    fun `clear backoff resets counter and decay anchor together`() {
        store.recordRebindAttempt(100L, 130L, "requested")
        store.recordRebindAttempt(200L, 320L, "requested")
        store.clearBackoff()
        val s = store.snapshot()
        assertEquals(0, s.rebindAttempts)
        assertEquals(0L, s.nextRebindAt)
        assertEquals(
            "锚点必须与计数一起清零：只清计数会让衰减立刻再次满足，退避序列永远停在第一次的 30 秒",
            0L,
            s.attemptsWindowStartAt
        )
        // 复位后下一次重绑必须重新起算
        store.recordRebindAttempt(5_000L, 5_030L, "requested")
        assertEquals(5_000L, store.snapshot().attemptsWindowStartAt)
    }

    @Test
    fun `delivery and probe timestamps persist`() {
        store.recordDelivery(100L)
        store.recordProbeOk(200L)
        store.recordCheck(300L)
        val s = store.snapshot()
        assertEquals(100L, s.lastDeliveryAt)
        assertEquals(200L, s.lastProbeOkAt)
        assertEquals(300L, s.lastCheckAt)
    }
}
