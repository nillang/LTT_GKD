package com.ltt.gkd.accessibility.scan

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.ltt.gkd.action.ActionExecutor
import com.ltt.gkd.data.rule.MatchTarget
import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.gesture.GestureSimulator
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 单轮扫描：三类候选、点击复核与第二次机会、慢路径预算。屏幕 1440x3200。
 */
class SkipScannerTest {

    private val W = 1440
    private val H = 3200
    private val pkg = "com.example.ad"
    private val skipRule = Rule(id = "app_skip", name = "app", packageName = pkg, priority = 100,
        match = MatchTarget(type = MatchType.TEXT, text = listOf("跳过")))
    private val universal = Rule(id = "universal", name = "u", priority = 1,
        match = MatchTarget(type = MatchType.TEXT, text = listOf("跳过", "Skip")))

    /** refresh 依次返回 [alive]：true = 点击后节点仍在。 */
    private fun node(text: String, bounds: Rect4, vararg alive: Boolean): AccessibilityNodeInfo = mockk(relaxed = true) {
        every { this@mockk.text } returns text
        every { contentDescription } returns null
        every { viewIdResourceName } returns null
        every { isClickable } returns true
        every { isVisibleToUser } returns true
        every { parent } returns null
        every { refresh() } returnsMany (alive.toList().ifEmpty { listOf(false) })
        every { getBoundsInScreen(any()) } answers {
            val r = firstArg<Rect>()
            r.left = bounds.left; r.top = bounds.top; r.right = bounds.right; r.bottom = bounds.bottom
        }
    }

    /** 按关键词返回节点的窗口根。 */
    private fun root(byText: Map<String, List<AccessibilityNodeInfo>>): AccessibilityNodeInfo = mockk(relaxed = true) {
        every { findAccessibilityNodeInfosByText(any()) } answers { byText[firstArg()] ?: emptyList() }
        every { packageName } returns pkg
    }

    /** [windowPkgs]：每次读取前台窗口包名时依次返回（最后一个重复）。 */
    private class Env(vararg windowPkgs: String = arrayOf("com.example.ad")) {
        val executor: ActionExecutor = mockk { coEvery { execute(any(), any(), any()) } returns true }
        val gesture: GestureSimulator = mockk { coEvery { tapAt(any<Rect>(), any()) } returns true }
        val window: AccessibilityNodeInfo = mockk(relaxed = true) { every { packageName } returnsMany windowPkgs.toList() }
        val service: AccessibilityService = mockk { every { rootInActiveWindow } returns window }
        var dfsRuns = 0
        val scanner = SkipScanner(service, executor, gesture) { _, _ -> dfsRuns++; emptyList() }
    }

    private val topRight = Rect4(1100, 100, 1400, 220)

    @Test
    fun `A类命中且点击生效返回Skipped`() = runTest {
        val e = Env()
        val r = root(mapOf("跳过" to listOf(node("跳过 5", topRight, false))))
        val out = e.scanner.scan(r, pkg, listOf(skipRule, universal), elapsedMs = 300, screenW = W, screenH = H)
        assertTrue(out is ScanOutcome.Skipped)
        assertEquals("app_skip", (out as ScanOutcome.Skipped).rule.id) // 归属高优先级规则
        coVerify(exactly = 0) { e.gesture.tapAt(any<Rect>(), any()) }
    }

    @Test
    fun `首次点击无效时用手势再点一次`() = runTest {
        val e = Env()
        val r = root(mapOf("跳过" to listOf(node("跳过", topRight, true, false))))
        val out = e.scanner.scan(r, pkg, listOf(skipRule), 300, W, H)
        assertTrue(out is ScanOutcome.Skipped)
        coVerify(exactly = 1) { e.gesture.tapAt(any<Rect>(), any()) }
    }

    @Test
    fun `点击后窗口切走视为成功且不二次点击`() = runTest {
        val e = Env(pkg, "com.other")
        val r = root(mapOf("跳过" to listOf(node("跳过", topRight, true, true))))
        val out = e.scanner.scan(r, pkg, listOf(skipRule), 300, W, H)
        assertTrue(out is ScanOutcome.Skipped)
        coVerify(exactly = 0) { e.gesture.tapAt(any<Rect>(), any()) }
    }

    /** 审查：扫描期间用户切到别的应用，CLICK_NODE 的坐标兜底可能点到新应用上——点击前必须确认前台。 */
    @Test
    fun `点击前窗口已切走则不点击`() = runTest {
        val e = Env("com.other")
        val r = root(mapOf("跳过" to listOf(node("跳过", topRight))))
        val out = e.scanner.scan(r, pkg, listOf(skipRule), 300, W, H)
        assertTrue(out is ScanOutcome.NoHit)
        coVerify(exactly = 0) { e.executor.execute(any(), any(), any()) }
        coVerify(exactly = 0) { e.gesture.tapAt(any<Rect>(), any()) }
    }

    @Test
    fun `两次都无效则该位置本次开屏不再点击`() = runTest {
        val e = Env()
        val stuck = node("跳过", topRight, true, true, true, true)
        val r = root(mapOf("跳过" to listOf(stuck)))
        assertTrue(e.scanner.scan(r, pkg, listOf(skipRule), 300, W, H) is ScanOutcome.NoHit)
        e.scanner.scan(r, pkg, listOf(skipRule), 900, W, H)
        coVerify(exactly = 1) { e.executor.execute(any(), any(), any()) }
    }

    @Test
    fun `整屏卡片文案是跳过也不点`() = runTest {
        val e = Env()
        val card = node("跳过", Rect4(0, 0, 1440, 1600))
        val out = e.scanner.scan(root(mapOf("跳过" to listOf(card))), pkg, listOf(skipRule), 300, W, H)
        assertTrue(out is ScanOutcome.NoHit)
        coVerify(exactly = 0) { e.executor.execute(any(), any(), any()) }
    }

    @Test
    fun `800ms前不查询数字`() = runTest {
        val e = Env()
        val r = root(emptyMap())
        e.scanner.scan(r, pkg, listOf(skipRule), 500, W, H)
        verify(exactly = 0) { r.findAccessibilityNodeInfosByText("5") }
    }

    /** 审查（G1 单轮 ≤150ms）：数字查询 9 次 IPC，只在开屏节拍做，事件触发的扫描只查跳过文案。 */
    @Test
    fun `非节拍扫描不查询数字`() = runTest {
        val e = Env()
        val r = root(emptyMap())
        e.scanner.scan(r, pkg, listOf(skipRule), 1000, W, H, beat = false)
        verify(exactly = 0) { r.findAccessibilityNodeInfosByText("5") }
        e.scanner.scan(r, pkg, listOf(skipRule), 1000, W, H, beat = true)
        verify(exactly = 1) { r.findAccessibilityNodeInfosByText("5") }
    }

    @Test
    fun `数字递减但无广告特征不点`() = runTest {
        val e = Env()
        e.scanner.scan(root(mapOf("5" to listOf(node("5", topRight)))), pkg, listOf(universal), 800, W, H)
        e.scanner.scan(root(mapOf("4" to listOf(node("4", topRight)))), pkg, listOf(universal), 1600, W, H)
        coVerify(exactly = 0) { e.executor.execute(any(), any(), any()) }
    }

    @Test
    fun `数字递减且有广告特征才点`() = runTest {
        val e = Env()
        val ad = node("广告", Rect4(40, 100, 200, 160))
        e.scanner.scan(root(mapOf("5" to listOf(node("5", topRight)), "广告" to listOf(ad))), pkg, listOf(universal), 800, W, H)
        val out = e.scanner.scan(root(mapOf("4" to listOf(node("4", topRight, false)), "广告" to listOf(ad))), pkg, listOf(universal), 1600, W, H)
        assertTrue(out is ScanOutcome.Skipped)
        assertEquals(Category.B_COUNTDOWN, (out as ScanOutcome.Skipped).category)
        assertEquals("universal", out.rule.id) // B/C 归属优先级最低（通用）规则
    }

    @Test
    fun `慢路径每次开屏最多两次`() = runTest {
        val e = Env()
        val r = root(emptyMap())
        repeat(3) { e.scanner.scan(r, pkg, listOf(universal), 1500L + it * 500, W, H) }
        assertEquals(2, e.dfsRuns)
        e.scanner.onNewLaunch()
        e.scanner.scan(r, pkg, listOf(universal), 1500, W, H)
        assertEquals(3, e.dfsRuns)
    }

    /** 审查：新引擎快速查询只认字面量规则，订阅里的正则规则原先在开屏窗口内永远不执行。 */
    @Test
    fun `正则规则在慢路径命中`() = runTest {
        val e = Env()
        val n = node("关闭广告 3", topRight, false)
        val regexRule = Rule(id = "re", name = "re", packageName = pkg, priority = 50,
            match = MatchTarget(type = MatchType.TEXT, text = listOf("关闭广告\\s*\\d"), regex = true))
        val scanner = SkipScanner(e.service, e.executor, e.gesture) { _, keep ->
            val v = FastQuery.toView(n)
            if (keep(v)) listOf(QueriedNode(n, v)) else emptyList()
        }
        val out = scanner.scan(root(emptyMap()), pkg, listOf(regexRule, universal), 1500, W, H)
        assertTrue(out is ScanOutcome.Skipped)
        assertEquals("re", (out as ScanOutcome.Skipped).rule.id) // 归属命中的正则规则
    }

    @Test
    fun `1500ms前不走慢路径`() = runTest {
        val e = Env()
        e.scanner.scan(root(emptyMap()), pkg, listOf(universal), 1400, W, H)
        assertEquals(0, e.dfsRuns)
    }
}
