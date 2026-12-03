package com.ltt.gkd.data.rule

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 严格按钮文案判定（2026-12-03）：命中关键词后，剩余部分去掉数字/空白/标点/填充词必须为空。
 * 真机误点样本：抖音搜索页"新电脑为什么要跳过联网"被当成跳过按钮反复点击。
 */
class TextMatchGuardTest {

    private val skip = MatchTarget(text = listOf("跳过", "跳过广告", "Skip"))

    private fun strict(text: String) = TextMatchGuard.matches(text, skip, strict = true)
    private fun loose(text: String) = TextMatchGuard.matches(text, skip, strict = false)

    @Test
    fun `常见跳过按钮文案全部命中`() {
        listOf(
            "跳过", "跳过 5", "5 跳过", "5s 跳过", "跳过 5s", "5秒 | 跳过", "跳过广告", "跳过广告 3",
            "点击跳过", "5秒后可跳过", "跳过 >", "跳过(3)", "Skip", "Skip Ad", "Skip Ads 5", "skip 3s"
        ).forEach { assertTrue("应命中：$it", strict(it)) }
    }

    @Test
    fun `抖音搜索历史真实样本不再命中`() {
        assertFalse(strict("新电脑为什么要跳过联网"))
    }

    @Test
    fun `含跳过的普通短语不命中`() {
        listOf("跳过联网", "如何跳过开机", "不跳过", "跳过片头片尾", "Skip intro").forEach {
            assertFalse("不应命中：$it", strict(it))
        }
    }

    @Test
    fun `宽松模式保持旧行为`() {
        assertTrue(loose("新电脑为什么要跳过联网"))
    }

    @Test
    fun `单字符与长度护栏在严格模式下不变`() {
        val x = MatchTarget(text = listOf("×"))
        assertTrue(TextMatchGuard.matches("×", x, strict = true))
        assertFalse(TextMatchGuard.matches("6.18L×2", x, strict = true))
        assertFalse(strict("跳过".repeat(9)))
    }
}
