package com.ltt.gkd.accessibility

import com.ltt.gkd.data.rule.MatchTarget
import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SkipOrchestrator 纯逻辑单测（R-M11）。
 *
 * 覆盖事件忽略、开屏窗口、候选过滤。
 */
class SkipOrchestratorTest {

    private fun rule(id: String, type: MatchType = MatchType.TEXT) =
        Rule(id = id, name = id, match = MatchTarget(type = type))

    // ---------- 忽略原因 ----------

    @Test
    fun `本应用自身窗口被忽略`() {
        assertEquals(
            SkipOrchestrator.IgnoreReason.SELF,
            SkipOrchestrator.ignoreReason("com.ltt.gkd", "com.ltt.gkd", false, false)
        )
    }

    @Test
    fun `系统界面被忽略`() {
        assertEquals(
            SkipOrchestrator.IgnoreReason.SYSTEM_UI,
            SkipOrchestrator.ignoreReason("com.android.settings", "com.ltt.gkd", true, false)
        )
    }

    @Test
    fun `白名单被忽略`() {
        assertEquals(
            SkipOrchestrator.IgnoreReason.WHITELIST,
            SkipOrchestrator.ignoreReason("com.tencent.mm", "com.ltt.gkd", false, true)
        )
    }

    @Test
    fun `普通应用正常处理`() {
        assertEquals(
            SkipOrchestrator.IgnoreReason.NONE,
            SkipOrchestrator.ignoreReason("com.taobao.taobao", "com.ltt.gkd", false, false)
        )
    }

    // ---------- 开屏窗口 ----------

    @Test
    fun `窗口内且未跳过仍在开屏窗口`() {
        assertTrue(SkipOrchestrator.isInSplashWindow(2_000L, 0L, false, 6_000L))
    }

    @Test
    fun `已跳过则关闭开屏窗口`() {
        assertFalse(SkipOrchestrator.isInSplashWindow(2_000L, 0L, true, 6_000L))
    }

    @Test
    fun `超过窗口时长则关闭开屏窗口`() {
        assertFalse(SkipOrchestrator.isInSplashWindow(7_000L, 0L, false, 6_000L))
    }

    // ---------- 候选过滤 ----------

    @Test
    fun `窗口外丢弃关键词规则`() {
        val candidates = listOf(rule("text", MatchType.TEXT), rule("desc", MatchType.DESC))
        assertTrue(SkipOrchestrator.effectiveCandidates(candidates, false).isEmpty())
    }

    @Test
    fun `窗口外保留精确 ID 规则`() {
        val candidates = listOf(rule("id", MatchType.ID), rule("text", MatchType.TEXT))
        val effective = SkipOrchestrator.effectiveCandidates(candidates, false)
        assertEquals(listOf("id"), effective.map { it.id })
    }

    @Test
    fun `窗口内保留全部候选`() {
        val candidates = listOf(rule("id", MatchType.ID), rule("text", MatchType.TEXT))
        assertEquals(2, SkipOrchestrator.effectiveCandidates(candidates, true).size)
    }

}
