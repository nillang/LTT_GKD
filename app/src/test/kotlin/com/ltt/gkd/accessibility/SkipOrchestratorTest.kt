package com.ltt.gkd.accessibility

import com.ltt.gkd.data.launch.AdSignalDetector
import com.ltt.gkd.data.rule.MatchTarget
import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.ocr.SplashGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SkipOrchestrator 纯逻辑单测（R-M11）。
 *
 * 覆盖事件忽略、空闲重入、开屏窗口、候选过滤、OCR 档位、广告归类、多候选策略。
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

    // ---------- 空闲重入 ----------

    @Test
    fun `同包名超阈值窗口事件视为空闲重入`() {
        assertTrue(SkipOrchestrator.isIdleReentry("a", "a", true, 10_000L, 0L, 5_000L))
    }

    @Test
    fun `包名变化不算空闲重入`() {
        assertFalse(SkipOrchestrator.isIdleReentry("b", "a", true, 10_000L, 0L, 5_000L))
    }

    @Test
    fun `内容变化事件不算空闲重入`() {
        assertFalse(SkipOrchestrator.isIdleReentry("a", "a", false, 10_000L, 0L, 5_000L))
    }

    @Test
    fun `未超过阈值不算空闲重入`() {
        assertFalse(SkipOrchestrator.isIdleReentry("a", "a", true, 3_000L, 0L, 5_000L))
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

    // ---------- OCR 档位 ----------

    @Test
    fun `结构预判 SKIP 时不做 OCR`() {
        assertEquals(
            SkipOrchestrator.OcrPlan.NONE,
            SkipOrchestrator.ocrPlan(SplashGate.Decision.SKIP)
        )
    }

    @Test
    fun `结构预判 SKIP_FULL_SCREEN 时只允许角部`() {
        assertEquals(
            SkipOrchestrator.OcrPlan.CORNER_ONLY,
            SkipOrchestrator.ocrPlan(SplashGate.Decision.SKIP_FULL_SCREEN)
        )
    }

    @Test
    fun `结构预判 OCR 时允许全屏`() {
        assertEquals(
            SkipOrchestrator.OcrPlan.FULL_SCREEN,
            SkipOrchestrator.ocrPlan(SplashGate.Decision.OCR)
        )
    }

    // ---------- 广告归类 ----------

    @Test
    fun `有广告信号归类为未跳过`() {
        assertEquals(
            SkipOrchestrator.LaunchClassification.NOT_SKIPPED,
            SkipOrchestrator.classification(AdSignalDetector.Signal.PRESENT)
        )
    }

    @Test
    fun `无广告信号归类为无广告`() {
        assertEquals(
            SkipOrchestrator.LaunchClassification.NO_AD,
            SkipOrchestrator.classification(AdSignalDetector.Signal.ABSENT)
        )
    }

    @Test
    fun `未知信号归类为无法判断`() {
        assertEquals(
            SkipOrchestrator.LaunchClassification.UNKNOWN,
            SkipOrchestrator.classification(AdSignalDetector.Signal.UNKNOWN)
        )
    }

    // ---------- 多候选策略 ----------

    @Test
    fun `零或一个候选为单点模式`() {
        assertEquals(SkipOrchestrator.AttemptMode.SINGLE, SkipOrchestrator.attemptMode(0))
        assertEquals(SkipOrchestrator.AttemptMode.SINGLE, SkipOrchestrator.attemptMode(1))
    }

    @Test
    fun `多个候选为逐个验证模式`() {
        assertEquals(SkipOrchestrator.AttemptMode.MULTI, SkipOrchestrator.attemptMode(2))
    }

    @Test
    fun `单候选点击后不复查`() {
        assertFalse(SkipOrchestrator.shouldVerifyAfterClick(0, 1))
    }

    @Test
    fun `多候选非最后一个需要复查`() {
        assertTrue(SkipOrchestrator.shouldVerifyAfterClick(0, 3))
        assertTrue(SkipOrchestrator.shouldVerifyAfterClick(1, 3))
    }

    @Test
    fun `多候选最后一个不复查`() {
        assertFalse(SkipOrchestrator.shouldVerifyAfterClick(2, 3))
    }

    @Test
    fun `越界索引不复查`() {
        assertFalse(SkipOrchestrator.shouldVerifyAfterClick(-1, 3))
        assertFalse(SkipOrchestrator.shouldVerifyAfterClick(3, 3))
    }
}
