package com.ltt.gkd.notification.data

import com.ltt.gkd.util.globalAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NotificationRule / NotificationRecord 单元测试（§10.4 任务①）。
 *
 * 覆盖 Moshi JSON 往返（序列化/反序列化/默认值回填）与动作字符串常量约定，
 * 保证规则模型字段演进时 JSON 格式不静默漂移（本地规则与未来订阅格式共用同一序列化）。
 */
class NotificationRuleTest {

    // ---------- NotificationRule JSON 往返 ----------

    @Test
    fun `规则 JSON 往返完整字段无损`() {
        val adapter = globalAdapter<NotificationRule>()
        val rule = NotificationRule(
            id = "n_test_1",
            name = "淘宝营销静默",
            packageName = "com.taobao.taobao",
            channelId = "promotion",
            enabled = false,
            priority = 80,
            throttleMs = 5000L,
            keywords = listOf("优惠券", "限时抢购"),
            caseInsensitive = false,
            action = NotificationActionType.SILENCE
        )
        val json = adapter.toJson(rule) // 序列化
        val back = adapter.fromJson(json) // 反序列化
        assertEquals(rule, back) // 全字段无损
    }

    @Test
    fun `规则 JSON 往返默认值字段无损`() {
        val adapter = globalAdapter<NotificationRule>()
        val rule = NotificationRule(id = "n_test_2", name = "应用级全静默") // 其余字段全走默认值
        val back = adapter.fromJson(adapter.toJson(rule))
        assertEquals(rule, back) // 默认值往返一致
        assertTrue(rule.keywords.isEmpty()) // 默认关键词为空 = 应用级全量匹配
        assertEquals(NotificationActionType.SILENCE, rule.action) // 默认动作为静默
        assertEquals(3000L, rule.throttleMs) // 默认节流 3s
    }

    @Test
    fun `旧版本 JSON 缺省新字段时回退默认值`() {
        val adapter = globalAdapter<NotificationRule>()
        // 模拟未来字段裁剪/旧数据缺省场景：手工构造缺 channelId/action 的 JSON
        val json = """{"id":"n_old","name":"旧规则","packageName":"com.x","enabled":true,"priority":50,"throttleMs":3000,"keywords":[],"caseInsensitive":true}"""
        val back = adapter.fromJson(json)
        assertEquals("", back?.channelId) // 缺省渠道回退空 = 任意渠道
        assertEquals(NotificationActionType.SILENCE, back?.action) // 缺省动作回退静默
    }

    // ---------- NotificationRecord JSON 往返 ----------

    @Test
    fun `通知记录 JSON 往返完整字段无损`() {
        val adapter = globalAdapter<NotificationRecord>()
        val rec = NotificationRecord(
            appName = "淘宝",
            packageName = "com.taobao.taobao",
            channelId = "promotion",
            channelName = "促销",
            title = "限时优惠券",
            text = "您有一张优惠券即将过期",
            action = "SILENCED",
            ruleId = "n_test_1",
            timestamp = 1789983976106L
        )
        val back = adapter.fromJson(adapter.toJson(rec))
        assertEquals(rec, back) // 全字段无损
    }

    @Test
    fun `通知记录缺省可选字段往返无损`() {
        val adapter = globalAdapter<NotificationRecord>()
        val rec = NotificationRecord(
            appName = "微信",
            packageName = "com.tencent.mm",
            action = "PASSED",
            timestamp = 1L
        )
        val back = adapter.fromJson(adapter.toJson(rec))
        assertEquals(rec, back) // 渠道/标题/正文缺省往返一致
        assertEquals("", back?.ruleId) // PASSED 时规则 ID 为空
    }

    // ---------- 动作字符串常量约定 ----------

    @Test
    fun `动作字符串常量与枚举语义对齐`() {
        // 常量与历史落库 action 字符串共用，改一处必须两处同步——测试固化该约定
        assertEquals("SILENCED", NotificationStore.ACTION_SILENCED)
        assertEquals("DISMISSED", NotificationStore.ACTION_DISMISSED)
        assertEquals("LOGGED", NotificationStore.ACTION_LOGGED)
        assertEquals("ADVICE", NotificationStore.ACTION_ADVICE)
        assertEquals("PASSED", NotificationStore.ACTION_PASSED)
    }
}
