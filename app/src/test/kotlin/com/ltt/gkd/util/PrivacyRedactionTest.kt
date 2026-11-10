package com.ltt.gkd.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 隐私摘要测试（R-m9 / L5）。
 *
 * 验收点：日志只能得到“长度 + 哈希前缀”，原文不可还原、不同原文可区分。
 */
class PrivacyRedactionTest {

    @Test
    fun `空值与空白返回 empty`() {
        assertEquals("empty", PrivacyRedaction.summary(null))
        assertEquals("empty", PrivacyRedaction.summary("   "))
    }

    @Test
    fun `摘要包含长度且不含原文`() {
        val raw = "您的验证码是 123456"
        val summary = PrivacyRedaction.summary(raw)
        assertTrue(summary.startsWith("len=${raw.length} "))
        assertFalse("摘要不得包含原文", summary.contains("123456"))
        assertTrue(summary.contains("sha="))
    }

    @Test
    fun `相同原文摘要稳定 不同原文可区分`() {
        val a = PrivacyRedaction.summary("限时优惠券")
        val b = PrivacyRedaction.summary("限时优惠券")
        val c = PrivacyRedaction.summary("限时红包")
        assertEquals(a, b)
        assertNotEquals(a, c)
    }

    @Test
    fun `哈希前缀固定 12 位`() {
        val summary = PrivacyRedaction.summary("abc")
        val sha = summary.substringAfter("sha=")
        assertEquals(12, sha.length)
    }

    @Test
    fun `URL 摘要只保留域名与哈希前缀`() {
        val raw = "https://example.com/private/rules.json?token=secret123"
        val summary = PrivacyRedaction.urlSummary(raw)
        assertTrue(summary.startsWith("host=example.com "))
        assertFalse("不得落盘路径", summary.contains("private"))
        assertFalse("不得落盘查询串/Token", summary.contains("secret123"))
        assertTrue(summary.contains("sha="))
    }

    @Test
    fun `非 URL 文本的域名回退为 unknown`() {
        val summary = PrivacyRedaction.urlSummary("rules.json")
        assertTrue(summary.startsWith("host=unknown "))
    }
}
