package com.ltt.gkd.notification.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 反向护栏单元测试（§10.5 N2-a 任务③）。
 *
 * 覆盖：护栏关键词强制放行 / 敏感应用硬豁免 / 护栏优先于规则匹配。
 * 核心原则：误杀即真实损失的通知（验证码/支付/订单等）绝不进入规则匹配。
 */
class NotificationGuardrailTest {

    private fun incoming(pkg: String = "com.x", title: String = "", text: String = "") =
        IncomingNotification(packageName = pkg, title = title, text = text) // 通知快照工厂

    // ---------- 护栏关键词 ----------

    @Test
    fun `验证码通知受护栏保护`() {
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(incoming(title = "您的验证码是 123456"))) // 标题命中
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(incoming(text = "动态密码 8888，5 分钟内有效"))) // 正文命中
    }

    @Test
    fun `支付订单快递类通知受护栏保护`() {
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(incoming(title = "支付成功"))) // 支付
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(incoming(title = "您的订单已发货"))) // 订单
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(incoming(title = "快递已到菜鸟驿站"))) // 快递
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(incoming(title = "取件码 6-2-3001"))) // 取件码
    }

    @Test
    fun `普通营销通知不受护栏保护`() {
        assertFalse(NotificationFilterEngine.isProtectedByGuardrail(incoming(title = "限时优惠券来了"))) // 纯营销
        assertFalse(NotificationFilterEngine.isProtectedByGuardrail(incoming(title = "签到有礼"))) // 拉活
        assertFalse(NotificationFilterEngine.isProtectedByGuardrail(incoming(pkg = "com.x", title = "普通通知"))) // 普通内容
    }

    @Test
    fun `护栏词在正文同样生效`() {
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(
            incoming(title = "双十一大促", text = "您有一笔账单待查看") // 标题营销但正文含账单
        )) // 正文护栏词胜出
    }

    // ---------- 2026-12-04：vivo 营销渠道上弱护栏词不护（真机：中国移动"一笔话费补贴待入账"被"话费"护住） ----------

    private fun onChannel(channel: String, title: String) =
        IncomingNotification(packageName = "com.x", channelId = channel, title = title)

    @Test
    fun `vivo营销渠道上的弱护栏词不护`() {
        assertFalse(NotificationFilterEngine.isProtectedByGuardrail(onChannel("VPushChannel_4", "一笔话费补贴待入账")))
        assertFalse(NotificationFilterEngine.isProtectedByGuardrail(onChannel("VPushChannel_0", "下单立减，支付享优惠")))
        assertFalse(NotificationFilterEngine.isProtectedByGuardrail(onChannel("VPushChannel_6", "你的专属账单福利")))
    }

    @Test
    fun `vivo营销渠道上的验证码仍受保护`() {
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(onChannel("VPushChannel_0", "您的验证码是 123456")))
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(onChannel("VPushChannel_6", "取件码 6-2-3001")))
    }

    @Test
    fun `非营销渠道的弱护栏词照常保护`() {
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(onChannel("VPushChannel_1", "欠费提醒：话费余额不足")))
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(onChannel("ORDER", "支付成功")))
    }

    // ---------- 敏感应用硬豁免 ----------

    @Test
    fun `短信电话应用全部豁免`() {
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(incoming(pkg = "com.android.mms", title = "任何内容"))) // 系统短信
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(incoming(pkg = "com.android.phone", title = "任何内容"))) // 电话
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(incoming(pkg = "com.android.dialer", title = "任何内容"))) // 拨号
    }

    @Test
    fun `shell 测试通道刻意不豁免`() {
        // com.android.shell 是 adb 测试通知通道，保留可测性（真机回归依赖它发测试通知）
        assertFalse(NotificationFilterEngine.isProtectedByGuardrail(incoming(pkg = "com.android.shell", title = "普通测试"))) // 不豁免
    }

    // ---------- 护栏优先级：evaluate 层端到端 ----------

    @Test
    fun `护栏优先于命中规则`() {
        val engine = NotificationFilterEngine() // 引擎
        // 一条会命中"优惠券"的规则 + 通知同时含验证码——护栏必须放行
        val ruleWillHit = com.ltt.gkd.notification.data.NotificationRule(
            id = "r1", name = "测试", keywords = listOf("优惠券"), action = com.ltt.gkd.notification.data.NotificationActionType.SILENCE
        )
        val hit = engine.evaluate(listOf(ruleWillHit), incoming(title = "验证码与优惠券"))
        assertTrue(NotificationFilterEngine.isProtectedByGuardrail(incoming(title = "验证码与优惠券"))) // 护栏命中
        org.junit.Assert.assertNull(hit) // 引擎放行（护栏先于规则）
    }
}
