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

    private fun strict(text: String) = TextMatchGuard.matches(text, skip)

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

    /** 2026-12-04 审查：双语、"剩余N秒"、"视频"、"Ads in"等真实按钮被严格判定误拒，导致漏跳。 */
    @Test
    fun `双语与倒计时说明类按钮文案命中`() {
        listOf("跳过 Skip", "Skip 跳过", "Skip Ads in 5s", "剩余5秒 跳过", "跳过视频", "倒计时3 跳过", "跳過 3", "剩餘3秒 跳過")
            .forEach { assertTrue("应命中：$it", TextMatchGuard.matches(it, MatchTarget(text = listOf("跳过", "跳過", "Skip")))) }
    }

    @Test
    fun `含跳过的普通短语不命中`() {
        listOf("跳过联网", "如何跳过开机", "不跳过", "跳过片头片尾", "Skip intro").forEach {
            assertFalse("不应命中：$it", strict(it))
        }
    }

    @Test
    fun `单字符与长度护栏在严格模式下不变`() {
        val x = MatchTarget(text = listOf("×"))
        assertTrue(TextMatchGuard.matches("×", x))
        assertFalse(TextMatchGuard.matches("6.18L×2", x))
        assertFalse(strict("跳过".repeat(9)))
    }
}
