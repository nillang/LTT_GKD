package com.ltt.gkd.notification.engine

import com.ltt.gkd.notification.data.NotificationActionType
import com.ltt.gkd.notification.data.NotificationRule
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 通知栏补扫（2026-12-04）：监听断开/进程冻结期间到达的通知不会触发 onNotificationPosted，
 * 重连后对通知栏现存通知补做一次判定，只清除会被取消的那些（静默/清除），其余不动、不落库。
 */
class NotificationSweepTest {

    private val engine = NotificationFilterEngine()
    private val marketing = NotificationRule(id = "m", name = "运营", channelId = "VPushChannel_0", keywords = emptyList())
    private val watch = NotificationRule(id = "w", name = "观察", keywords = listOf("观察词"), action = NotificationActionType.LOG_ONLY)

    private fun n(channel: String, title: String) = IncomingNotification(packageName = "com.x", channelId = channel, title = title)

    @Test
    fun `只返回会被取消的通知`() {
        val active = listOf(
            "k1" to n("VPushChannel_0", "大家都在看"),
            "k2" to n("VPushChannel_1", "欠费提醒"),
            "k3" to n("VPushChannel_2", "观察词")
        )
        val out = engine.sweep(listOf(marketing, watch), active)
        assertEquals(listOf("k1"), out.map { it.first })
        assertEquals("m", out.single().second.id)
    }

    @Test
    fun `护栏通知补扫也不清除`() {
        val out = engine.sweep(listOf(marketing), listOf("k1" to n("VPushChannel_0", "您的验证码是 1234")))
        assertEquals(emptyList<Pair<String, NotificationRule>>(), out)
    }
}
