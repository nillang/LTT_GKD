package com.ltt.gkd.accessibility.scan

import com.ltt.gkd.data.rule.MatchTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 候选判定纯逻辑：屏幕 1440x3200；四角 = 上/下 22%（704px）× 左/右 35%（504px）；6% 面积 = 276480。
 */
class SplashCandidatesTest {

    private val W = 1440
    private val H = 3200
    private val skipBtn = Rect4(1100, 100, 1400, 220)

    private fun view(
        text: String? = null,
        desc: String? = null,
        id: String? = null,
        bounds: Rect4 = skipBtn,
        target: Rect4 = bounds,
        visible: Boolean = true
    ) = NodeView(text, desc, id, bounds, target, visible)

    private fun inCorner(r: Rect4) = SplashCandidates.inCorner(view(bounds = r), W, H)
    private fun value(t: String) = SplashCandidates.countdownValue(view(text = t))
    private fun isIdHint(id: String) = SplashCandidates.isIdHint(view(id = id))

    // ---------- 安全闸 ----------

    @Test
    fun `点击目标过大不点`() =
        assertFalse(SplashCandidates.passesSafety(view(target = Rect4(0, 0, 1440, 400)), W, H))

    @Test
    fun `小按钮通过安全闸`() = assertTrue(SplashCandidates.passesSafety(view(), W, H))

    @Test
    fun `不可见不通过`() = assertFalse(SplashCandidates.passesSafety(view(visible = false), W, H))

    @Test
    fun `中心在屏外不通过`() {
        val off = Rect4(1500, 100, 1600, 200)
        assertFalse(SplashCandidates.passesSafety(view(bounds = off, target = off), W, H))
    }

    // ---------- 四角区域 ----------

    @Test
    fun `右上角与左下角在角落区域`() {
        assertTrue(inCorner(Rect4(1300, 80, 1400, 180)))
        assertTrue(inCorner(Rect4(40, 3000, 200, 3100)))
    }

    @Test
    fun `屏幕中央不在角落区域`() = assertFalse(inCorner(Rect4(600, 1500, 800, 1600)))

    // ---------- 跳过文案 / ID ----------

    @Test
    fun `文案或描述命中严格按钮文案`() {
        val t = MatchTarget(text = listOf("跳过"))
        assertTrue(SplashCandidates.classifyLabel(view(text = "跳过 5"), t))
        assertTrue(SplashCandidates.classifyLabel(view(desc = "跳过广告"), t))
        assertFalse(SplashCandidates.classifyLabel(view(text = "新电脑为什么要跳过联网"), t))
    }

    @Test
    fun `ID提示词`() {
        assertTrue(isIdHint("tv_skip"))
        assertTrue(isIdHint("btnJump"))
        assertFalse(isIdHint("skip_close"))
        assertFalse(isIdHint("title"))
    }

    // ---------- 数字倒计时 ----------

    @Test
    fun `倒计时文案解析`() {
        assertEquals(5, value("5"))
        assertEquals(3, value("3s"))
        assertEquals(4, value("4 秒"))
        assertNull(value("5折"))
        assertNull(value("100"))
    }

    @Test
    fun `数值递减且间隔够才确认`() {
        val t = CountdownTracker()
        val v = view(text = "5")
        assertFalse(t.observe(v, 5, 0))
        assertFalse(t.observe(v, 4, 500)) // 间隔不足 700ms，且不更新基准
        assertTrue(t.observe(v, 4, 900)) // 与基准 5@0 比：间隔 900 且变小
    }

    @Test
    fun `数值不变不算倒计时`() {
        val t = CountdownTracker()
        val v = view(text = "3")
        t.observe(v, 3, 0)
        assertFalse(t.observe(v, 3, 2000))
    }

    @Test
    fun `数值增大不算倒计时`() {
        val t = CountdownTracker()
        val v = view(text = "3")
        t.observe(v, 3, 0)
        assertFalse(t.observe(v, 4, 1000))
    }

    @Test
    fun `位置偏移超过24px视为不同节点`() {
        val t = CountdownTracker()
        t.observe(view(text = "5"), 5, 0)
        val shifted = Rect4(skipBtn.left + 30, skipBtn.top, skipBtn.right + 30, skipBtn.bottom)
        assertFalse(t.observe(view(text = "4", bounds = shifted), 4, 1000))
    }

    @Test
    fun `重置后重新计时`() {
        val t = CountdownTracker()
        val v = view(text = "5")
        t.observe(v, 5, 0)
        t.reset()
        assertFalse(t.observe(v, 4, 1000))
    }
}
