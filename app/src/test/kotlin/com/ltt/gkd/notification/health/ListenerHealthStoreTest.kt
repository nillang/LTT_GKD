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
        store.recordRebindAttempt(130L, "requested")
        store.recordConnected(200L)
        val s = store.snapshot()
        assertEquals(200L, s.lastConnectedAt)
        assertEquals(0, s.rebindAttempts)
        assertEquals(0L, s.nextRebindAt)
        assertEquals("connected", s.lastRebindResult)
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
        store.recordRebindAttempt(130L, "requested")
        store.recordRebindAttempt(320L, "request_failed")
        val s = store.snapshot()
        assertEquals(2, s.rebindAttempts)
        assertEquals(320L, s.nextRebindAt)
        assertEquals("request_failed", s.lastRebindResult)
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
