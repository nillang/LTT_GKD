package com.ltt.gkd.accessibility.scan

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 快速查询与预算遍历：关键词去重后每个只查一次、同一节点只算一次、
 * 点击目标只取 2 层内可点击祖先、预算到期立即停止。
 */
class FastQueryTest {

    private fun node(
        text: String? = null,
        bounds: Rect4 = Rect4(1100, 100, 1400, 220),
        clickable: Boolean = false,
        parent: AccessibilityNodeInfo? = null,
        children: List<AccessibilityNodeInfo> = emptyList()
    ): AccessibilityNodeInfo = mockk(relaxed = true) {
        every { this@mockk.text } returns text
        every { contentDescription } returns null
        every { viewIdResourceName } returns null
        every { isClickable } returns clickable
        every { isVisibleToUser } returns true
        every { this@mockk.parent } returns parent
        every { childCount } returns children.size
        children.forEachIndexed { i, c -> every { getChild(i) } returns c }
        every { getBoundsInScreen(any()) } answers {
            val r = firstArg<Rect>()
            r.left = bounds.left; r.top = bounds.top; r.right = bounds.right; r.bottom = bounds.bottom
        }
    }

    @Test
    fun `同一节点多关键词只保留一个`() {
        val btn = node(text = "跳过广告")
        val root: AccessibilityNodeInfo = mockk(relaxed = true) {
            every { findAccessibilityNodeInfosByText(any()) } returns listOf(btn)
        }
        assertEquals(1, FastQuery.byTexts(root, listOf("跳过", "跳过广告")).size)
    }

    @Test
    fun `关键词去重后每个只查询一次`() {
        val root: AccessibilityNodeInfo = mockk(relaxed = true) {
            every { findAccessibilityNodeInfosByText(any()) } returns emptyList()
        }
        FastQuery.queryCount = 0
        FastQuery.byTexts(root, listOf("跳过", "跳过", " Skip "))
        verify(exactly = 1) { root.findAccessibilityNodeInfosByText("跳过") }
        verify(exactly = 1) { root.findAccessibilityNodeInfosByText("Skip") }
        assertEquals(2, FastQuery.queryCount)
    }

    @Test
    fun `目标区域取两层内可点击祖先`() {
        val parentBounds = Rect4(1000, 50, 1420, 260)
        val parent = node(bounds = parentBounds, clickable = true)
        val v = FastQuery.toView(node(text = "跳过", parent = parent))
        assertEquals(parentBounds, v.targetBounds)
    }

    @Test
    fun `三层以上的可点击祖先不采用`() {
        val far = node(bounds = Rect4(0, 0, 1440, 3200), clickable = true)
        val p2 = node(bounds = Rect4(900, 0, 1440, 300), parent = far)
        val p1 = node(bounds = Rect4(1000, 50, 1420, 260), parent = p2)
        val selfBounds = Rect4(1100, 100, 1400, 220)
        val v = FastQuery.toView(node(text = "跳过", bounds = selfBounds, parent = p1))
        assertEquals(selfBounds, v.targetBounds)
    }

    /** 真机：系统查询不区分大小写且按子串匹配，"Ad" 命中哔哩哔哩首页的 Download 等文字，误判为有广告。 */
    @Test
    fun `广告特征中的英文关键词须为独立单词`() {
        fun rootWith(text: String): AccessibilityNodeInfo {
            val n = node(text = text)
            return mockk(relaxed = true) { every { findAccessibilityNodeInfosByText("Ad") } returns listOf(n) }
        }
        assertEquals(false, FastQuery.anyText(rootWith("Download"), listOf("Ad")))
        assertEquals(false, FastQuery.anyText(rootWith("ad"), listOf("Ad")))
        assertEquals(true, FastQuery.anyText(rootWith("Ad"), listOf("Ad")))
        assertEquals(true, FastQuery.anyText(rootWith("Ad · 3s"), listOf("Ad")))
    }

    @Test
    fun `广告特征中的中文关键词按包含匹配`() {
        val n = node(text = "品牌广告")
        val root: AccessibilityNodeInfo = mockk(relaxed = true) { every { findAccessibilityNodeInfosByText("广告") } returns listOf(n) }
        assertEquals(true, FastQuery.anyText(root, listOf("广告")))
    }

    /** 短 ID（只有名字）原由全树遍历后缀匹配，现补全为"包名:id/短名"后直接查询。 */
    @Test
    fun `短ID补全为完整viewId`() {
        assertEquals(
            listOf("com.x:id/skip", "com.ad.sdk:id/close"),
            FastQuery.fullViewIds("com.x", listOf("skip", "com.ad.sdk:id/close", " "))
        )
    }

    @Test
    fun `预算到期立即停止遍历`() {
        val leaves = (0 until 10).map { node(text = "n$it") }
        val root = node(children = leaves)
        var clock = 0L
        val kept = BudgetedDfs.collect(root, deadlineMs = 300, maxNodes = 300, nowMs = { clock.also { clock += 100 } }) { true }
        assertTrue("访问节点数应 <= 4，实际 ${kept.size}", kept.size <= 4)
    }

    @Test
    fun `达到节点上限停止遍历`() {
        val leaves = (0 until 10).map { node(text = "n$it") }
        val kept = BudgetedDfs.collect(node(children = leaves), deadlineMs = 10_000, maxNodes = 5, nowMs = { 0L }) { true }
        assertEquals(5, kept.size)
    }
}
