package com.ltt.gkd.notification.engine

import com.ltt.gkd.notification.data.NotificationActionType
import com.ltt.gkd.notification.data.NotificationRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NotificationFilterEngine 单元测试（§10.4 任务②）。
 *
 * 覆盖：包名/渠道/关键词三段式匹配语义、应用级空关键词全量匹配、
 * 大小写、优先级选择、禁用规则跳过。纯 JVM 逻辑，无 Android 依赖。
 */
class NotificationFilterEngineTest {

    private val engine = NotificationFilterEngine() // 被测引擎

    private fun rule( // 测试规则工厂
        id: String, // 规则 ID
        name: String = "测试规则", // 规则名
        packageName: String = "", // 包名（空 = 任意应用）
        channelId: String = "", // 渠道（空 = 任意渠道）
        keywords: List<String> = emptyList(), // 关键词（空 = 全量匹配）
        enabled: Boolean = true, // 启用开关
        priority: Int = 50, // 优先级
        caseInsensitive: Boolean = true, // 大小写
        action: NotificationActionType = NotificationActionType.SILENCE // 动作
    ) = NotificationRule( // 构造规则
        id = id, name = name, packageName = packageName, channelId = channelId,
        enabled = enabled, priority = priority, throttleMs = 3000L,
        keywords = keywords, caseInsensitive = caseInsensitive, action = action
    )

    private fun incoming(pkg: String = "com.taobao.taobao", channel: String = "promotion", title: String = "", text: String = "") =
        IncomingNotification(packageName = pkg, channelId = channel, title = title, text = text) // 测试通知工厂

    // ---------- 单规则匹配语义 ----------

    @Test
    fun `包名精确匹配且不一致时不命中`() {
        val r = rule("r1", packageName = "com.tencent.mm")
        assertFalse(NotificationFilterEngine.matches(r, incoming(pkg = "com.taobao.taobao"))) // 包名不同
        assertTrue(NotificationFilterEngine.matches(r, incoming(pkg = "com.tencent.mm"))) // 包名相同
    }

    @Test
    fun `规则包名为空匹配任意应用`() {
        val r = rule("r1", packageName = "") // 空 = 任意应用
        assertTrue(NotificationFilterEngine.matches(r, incoming(pkg = "com.any.app"))) // 任意包都命中
    }

    @Test
    fun `渠道精确匹配且不一致时不命中`() {
        val r = rule("r1", packageName = "com.taobao.taobao", channelId = "promotion")
        assertFalse(NotificationFilterEngine.matches(r, incoming(channel = "chat"))) // 渠道不同
        assertTrue(NotificationFilterEngine.matches(r, incoming(channel = "promotion"))) // 渠道相同
    }

    @Test
    fun `小黑盒渠道规则只静默 109361`() {
        val r = rule("xhh_news", packageName = "com.max.xiaoheihe", channelId = "109361")
        assertTrue(NotificationFilterEngine.matches(r, incoming(pkg = "com.max.xiaoheihe", channel = "109361", title = "鸣潮")))
        assertFalse(NotificationFilterEngine.matches(r, incoming(pkg = "com.max.xiaoheihe", channel = "109356", title = "普通消息")))
        assertFalse(NotificationFilterEngine.matches(r, incoming(pkg = "com.max.xiaoheihe", channel = "109365", title = "普通消息")))
        assertFalse(NotificationFilterEngine.matches(r, incoming(pkg = "com.max.xiaoheihe", channel = "109363", title = "普通消息")))
    }

    @Test
    fun `渠道与关键词同时存在时需同时满足`() {
        val r = rule("xhh_news_kw", packageName = "com.max.xiaoheihe", channelId = "109361", keywords = listOf("鸣潮"))
        assertTrue(NotificationFilterEngine.matches(r, incoming(pkg = "com.max.xiaoheihe", channel = "109361", title = "鸣潮 新版本上线")))
        assertFalse(NotificationFilterEngine.matches(r, incoming(pkg = "com.max.xiaoheihe", channel = "109361", title = "CS2 赛事速递")))
        assertFalse(NotificationFilterEngine.matches(r, incoming(pkg = "com.max.xiaoheihe", channel = "109365", title = "鸣潮")))
    }

    @Test
    fun `小黑盒无关键词标题仍命中渠道规则且优先于应用级规则`() {
        val appLevel = rule("app_level", packageName = "com.max.xiaoheihe", keywords = listOf("热点", "资讯"), priority = 110)
        val channel = rule("channel", packageName = "com.max.xiaoheihe", channelId = "109361", priority = 111)
        val rules = listOf(appLevel, channel)
        assertEquals("channel", engine.evaluate(rules, incoming(pkg = "com.max.xiaoheihe", channel = "109361", title = "CS2 赛事速递"))?.id)
        assertNull(engine.evaluate(rules, incoming(pkg = "com.max.xiaoheihe", channel = "109356", title = "普通消息"))) // 无关键词的订阅渠道放行
    }

    @Test
    fun `规则渠道为空匹配任意渠道`() {
        val r = rule("r1", packageName = "com.taobao.taobao", channelId = "")
        assertTrue(NotificationFilterEngine.matches(r, incoming(channel = "any_channel"))) // 任意渠道命中
    }

    @Test
    fun `无关键词匹配该应用全部通知`() {
        val r = rule("r1", packageName = "com.taobao.taobao") // 空关键词 = 应用级开关
        assertTrue(NotificationFilterEngine.matches(r, incoming(title = "", text = ""))) // 空标题空正文也命中
        assertTrue(NotificationFilterEngine.matches(r, incoming(title = "任意内容"))) // 任意内容命中
    }

    @Test
    fun `关键词在标题或正文命中均算命中`() {
        val r = rule("r1", packageName = "com.taobao.taobao", keywords = listOf("优惠券"))
        assertTrue(NotificationFilterEngine.matches(r, incoming(title = "限时优惠券来了"))) // 标题命中
        assertTrue(NotificationFilterEngine.matches(r, incoming(title = "淘宝", text = "您有一张优惠券"))) // 正文命中
        assertFalse(NotificationFilterEngine.matches(r, incoming(title = "包裹已发出", text = "注意查收"))) // 均未命中
    }

    @Test
    fun `多关键词任一命中`() {
        val r = rule("r1", keywords = listOf("红包", "砍一刀"))
        assertTrue(NotificationFilterEngine.matches(r, incoming(title = "帮我砍一刀"))) // 第二个关键词命中
    }

    @Test
    fun `大小写敏感开关生效`() {
        val r = rule("r1", keywords = listOf("Skip"), caseInsensitive = false)
        assertTrue(NotificationFilterEngine.matches(r, incoming(title = "Skip Ad"))) // 大小写一致命中
        assertFalse(NotificationFilterEngine.matches(r, incoming(title = "skip ad"))) // 大小写不一致不命中
    }

    @Test
    fun `全空白关键词视为无有效匹配词不命中`() {
        // 安全语义（对齐 §1.3 宁可漏跳不误点）：keywords 仅含空白串时，
        // keywordHit 全部忽略 → 无有效匹配词 → 不命中，绝不静默该应用全部通知
        val r = rule("r1", keywords = listOf("  "))
        assertFalse(NotificationFilterEngine.matches(r, incoming(title = "任何"))) // 空白关键词不构成全量匹配
    }

    // ---------- evaluate 多规则选择 ----------

    @Test
    fun `按优先级降序取首条命中`() {
        val low = rule("low", keywords = listOf("券"), priority = 50)
        val high = rule("high", keywords = listOf("券"), priority = 100)
        val hit = engine.evaluate(listOf(low, high), incoming(title = "优惠券"))
        assertSame(high, hit) // 高优先级规则胜出
    }

    @Test
    fun `高优先级未命中时回退低优先级`() {
        val high = rule("high", keywords = listOf("不存在的词"), priority = 100)
        val low = rule("low", keywords = listOf("券"), priority = 50)
        val hit = engine.evaluate(listOf(high, low), incoming(title = "优惠券"))
        assertSame(low, hit) // 高优先级未命中，低优先级兜底
    }

    @Test
    fun `禁用规则被跳过`() {
        val disabled = rule("off", keywords = listOf("券"), enabled = false, priority = 100)
        val enabledLow = rule("on", keywords = listOf("券"), priority = 50)
        val hit = engine.evaluate(listOf(disabled, enabledLow), incoming(title = "优惠券"))
        assertSame(enabledLow, hit) // 禁用的高优先级规则被跳过
    }

    @Test
    fun `全部规则未命中返回 null 放行`() {
        val r = rule("r1", keywords = listOf("不存在的词"))
        assertNull(engine.evaluate(listOf(r), incoming(title = "普通通知"))) // 无命中返回 null
    }

    @Test
    fun `空规则列表返回 null 放行`() {
        assertNull(engine.evaluate(emptyList(), incoming(title = "任何"))) // 空列表放行
    }

    @Test
    fun `同优先级保持原始顺序`() {
        val first = rule("first", keywords = listOf("券"), priority = 50)
        val second = rule("second", keywords = listOf("券"), priority = 50)
        val hit = engine.evaluate(listOf(first, second), incoming(title = "优惠券"))
        assertSame(first, hit) // 同优先级先加入者优先（sortedByDescending 稳定排序）
    }
}
