package com.ltt.gkd.notification.engine

import com.ltt.gkd.notification.data.NotificationRule
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 通知规则排序缓存测试（R-m8）。
 *
 * 同一规则快照的排序结果被复用，但快照变化后必须重建，不能返回旧顺序的命中。
 */
class NotificationEngineSortTest {

    private val engine = NotificationFilterEngine()

    private fun rule(id: String, priority: Int, keyword: String) = NotificationRule(
        id = id, name = id, packageName = "", channelId = "", enabled = true,
        priority = priority, throttleMs = 0L, keywords = listOf(keyword),
        caseInsensitive = true, action = com.ltt.gkd.notification.data.NotificationActionType.SILENCE
    )

    private fun incoming(text: String) = IncomingNotification(
        packageName = "com.test", channelId = "", title = text, text = ""
    )

    @Test
    fun `同一快照重复评估结果稳定`() {
        val low = rule("low", 10, "券")
        val high = rule("high", 100, "券")
        val snapshot = listOf(low, high)
        repeat(5) {
            assertSame(high, engine.evaluate(snapshot, incoming("优惠券")))
        }
    }

    @Test
    fun `规则快照变化后缓存重建`() {
        val first = listOf(rule("a", 100, "券"), rule("b", 10, "券"))
        assertSame(first[0], engine.evaluate(first, incoming("优惠券")))

        val second = listOf(rule("c", 100, "红包"), rule("d", 10, "券"))
        assertSame("新快照应命中新规则", second[1], engine.evaluate(second, incoming("优惠券")))
    }

    @Test
    fun `空规则快照返回 null`() {
        assertNull(engine.evaluate(emptyList(), incoming("优惠券")))
    }
}
