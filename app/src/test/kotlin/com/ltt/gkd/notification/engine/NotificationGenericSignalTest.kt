package com.ltt.gkd.notification.engine

import com.ltt.gkd.notification.data.NotificationRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 跨品牌通用信号（2026-12-04）：各品牌推送渠道 ID 不同，但渠道显示名多含"运营/营销/推荐"，
 * Android 标准分类有 promo / recommendation。规则可按渠道名关键词与通知分类匹配，不写死渠道 ID。
 */
class NotificationGenericSignalTest {

    private fun n(channelName: String = "", category: String = "", title: String = "普通内容") =
        IncomingNotification(packageName = "com.any", channelId = "any_id", title = title, channelName = channelName, category = category)

    private val byName = NotificationRule(id = "n", name = "渠道名", channelNameKeywords = listOf("运营", "营销"))
    private val byCategory = NotificationRule(id = "c", name = "分类", categories = listOf("promo", "recommendation"))

    @Test
    fun `渠道名含关键词即命中`() {
        assertTrue(NotificationFilterEngine.matches(byName, n(channelName = "运营消息")))
        assertTrue(NotificationFilterEngine.matches(byName, n(channelName = "营销通知")))
        assertFalse(NotificationFilterEngine.matches(byName, n(channelName = "系统消息")))
        assertFalse(NotificationFilterEngine.matches(byName, n(channelName = "")))
    }

    @Test
    fun `标准通知分类命中`() {
        assertTrue(NotificationFilterEngine.matches(byCategory, n(category = "promo")))
        assertTrue(NotificationFilterEngine.matches(byCategory, n(category = "recommendation")))
        assertFalse(NotificationFilterEngine.matches(byCategory, n(category = "msg")))
        assertFalse(NotificationFilterEngine.matches(byCategory, n()))
    }

    /** 2026-12-04 审查："运营"包含匹配会把"运营商通知"当营销，话费/欠费提醒被静默。 */
    @Test
    fun `运营商渠道不算营销`() {
        assertFalse(NotificationFilterEngine.matches(byName, n(channelName = "运营商通知")))
        assertFalse(NotificationFilterEngine.matches(byName, n(channelName = "运营商消息")))
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(n(channelName = "运营商通知", title = "话费余额不足")))
        assertTrue(NotificationFilterEngine.matches(byName, n(channelName = "运营消息")))
    }

    @Test
    fun `营销信号来源上的弱护栏词不护`() {
        assertFalse(NotificationFilterEngine.isProtectedByGuardrail(n(channelName = "营销通知", title = "话费补贴待领取")))
        assertFalse(NotificationFilterEngine.isProtectedByGuardrail(n(category = "promo", title = "支付立减")))
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(n(channelName = "营销通知", title = "验证码 1234")))
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(n(channelName = "交易提醒", title = "支付成功")))
    }
}
