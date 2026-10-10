package com.ltt.gkd.data.rule

import android.view.accessibility.AccessibilityNodeInfo
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * RuleMatcher 单元测试。
 *
 * 通过 mockk mock [AccessibilityNodeInfo]（Android final class），
 * 模拟控件树结构，验证 TEXT/DESC/ID/OCR 四种匹配类型。
 *
 * 约定：默认 mock childCount=0（叶子节点），让 NodeUtils.findFirst 仅检查根节点。
 */
class RuleMatcherTest {

    private lateinit var root: AccessibilityNodeInfo
    private lateinit var matcher: RuleMatcher

    @Before
    fun setup() {
        root = mockk(relaxed = true)
        // relaxed 模式下 childCount 默认返回 0，刚好是叶子节点
        matcher = RuleMatcher()
    }

    private fun rule(
        type: MatchType,
        text: List<String> = emptyList(),
        ids: List<String> = emptyList(),
        regex: Boolean = false,
        caseInsensitive: Boolean = true,
        enabled: Boolean = true
    ) = Rule(
        id = "test",
        name = "test",
        enabled = enabled,
        match = MatchTarget(
            type = type,
            text = text,
            ids = ids,
            regex = regex,
            caseInsensitive = caseInsensitive
        )
    )

    // ---------- null / 禁用 ----------

    @Test
    fun `null root 返回 null`() {
        val r = rule(MatchType.TEXT, text = listOf("跳过"))
        assertNull(matcher.match(null, r))
    }

    @Test
    fun `禁用规则返回 null`() {
        val r = rule(MatchType.TEXT, text = listOf("跳过"), enabled = false)
        assertNull(matcher.match(root, r))
    }

    // ---------- TEXT 匹配 ----------

    @Test
    fun `TEXT 类型匹配 text 属性`() {
        every { root.text } returns "点击跳过广告"
        every { root.contentDescription } returns null
        val r = rule(MatchType.TEXT, text = listOf("跳过广告"))
        assertSame(root, matcher.match(root, r))
    }

    @Test
    fun `TEXT 类型匹配 contentDescription（text 为 null 时回退）`() {
        every { root.text } returns null
        every { root.contentDescription } returns "跳过广告"
        val r = rule(MatchType.TEXT, text = listOf("跳过广告"))
        assertSame(root, matcher.match(root, r))
    }

    @Test
    fun `TEXT 类型大小写不敏感`() {
        every { root.text } returns "Click SKIP AD"
        every { root.contentDescription } returns null
        val r = rule(MatchType.TEXT, text = listOf("skip"), caseInsensitive = true)
        assertSame(root, matcher.match(root, r))
    }

    @Test
    fun `TEXT 类型关键词不匹配时返回 null`() {
        every { root.text } returns "关闭广告"
        every { root.contentDescription } returns null
        val r = rule(MatchType.TEXT, text = listOf("跳过"))
        assertNull(matcher.match(root, r))
    }

    @Test
    fun `TEXT 类型多个关键词任一命中`() {
        every { root.text } returns "关闭"
        every { root.contentDescription } returns null
        val r = rule(MatchType.TEXT, text = listOf("跳过", "关闭"))
        assertSame(root, matcher.match(root, r))
    }

    @Test
    fun `TEXT 类型空关键词列表返回 null`() {
        every { root.text } returns "跳过广告"
        val r = rule(MatchType.TEXT, text = emptyList())
        assertNull(matcher.match(root, r))
    }

    @Test
    fun `TEXT 类型节点 text 和 desc 都为 null 时返回 null`() {
        every { root.text } returns null
        every { root.contentDescription } returns null
        val r = rule(MatchType.TEXT, text = listOf("跳过"))
        assertNull(matcher.match(root, r))
    }

    // ---------- DESC 匹配 ----------

    @Test
    fun `DESC 类型匹配 contentDescription`() {
        every { root.contentDescription } returns "跳过广告"
        val r = rule(MatchType.DESC, text = listOf("跳过广告"))
        assertSame(root, matcher.match(root, r))
    }

    @Test
    fun `DESC 类型不匹配 text 属性（仅匹配 desc）`() {
        every { root.text } returns "跳过广告"
        every { root.contentDescription } returns null
        val r = rule(MatchType.DESC, text = listOf("跳过广告"))
        // text 命中也不应被 DESC 类型返回
        assertNull(matcher.match(root, r))
    }

    @Test
    fun `DESC 类型关键词不匹配时返回 null`() {
        every { root.contentDescription } returns "其他内容"
        val r = rule(MatchType.DESC, text = listOf("跳过"))
        assertNull(matcher.match(root, r))
    }

    @Test
    fun `DESC 类型空关键词返回 null`() {
        every { root.contentDescription } returns "跳过"
        val r = rule(MatchType.DESC, text = emptyList())
        assertNull(matcher.match(root, r))
    }

    // ---------- ID 匹配 ----------

    @Test
    fun `ID 类型精确匹配 viewIdResourceName`() {
        every { root.viewIdResourceName } returns "com.tencent.mm:id/skip_btn"
        val r = rule(MatchType.ID, ids = listOf("com.tencent.mm:id/skip_btn"))
        assertSame(root, matcher.match(root, r))
    }

    @Test
    fun `ID 类型 endsWith 简写匹配`() {
        every { root.viewIdResourceName } returns "com.tencent.mm:id/skip_btn"
        // 只传短名 "skip_btn"，应通过 ":id/skip_btn" 后缀匹配
        val r = rule(MatchType.ID, ids = listOf("skip_btn"))
        assertSame(root, matcher.match(root, r))
    }

    @Test
    fun `ID 类型多个 id 任一命中`() {
        every { root.viewIdResourceName } returns "com.x:id/close"
        val r = rule(MatchType.ID, ids = listOf("com.x:id/skip", "com.x:id/close"))
        assertSame(root, matcher.match(root, r))
    }

    @Test
    fun `ID 类型不匹配时返回 null`() {
        every { root.viewIdResourceName } returns "com.x:id/other"
        val r = rule(MatchType.ID, ids = listOf("com.x:id/skip"))
        assertNull(matcher.match(root, r))
    }

    @Test
    fun `ID 类型节点 id 为 null 时返回 null`() {
        every { root.viewIdResourceName } returns null
        val r = rule(MatchType.ID, ids = listOf("skip"))
        assertNull(matcher.match(root, r))
    }

    @Test
    fun `ID 类型空 ids 列表返回 null`() {
        every { root.viewIdResourceName } returns "com.x:id/skip"
        val r = rule(MatchType.ID, ids = emptyList())
        assertNull(matcher.match(root, r))
    }

    // ---------- OCR ----------

    @Test
    fun `OCR 类型始终返回 null（由 OcrManager 单独处理）`() {
        val r = rule(MatchType.OCR)
        assertNull(matcher.match(root, r))
    }

    // ---------- 子节点遍历 ----------

    @Test
    fun `TEXT 匹配命中的是子节点而非根节点`() {
        val child = mockk<AccessibilityNodeInfo>(relaxed = true)
        every { root.childCount } returns 1
        every { root.getChild(0) } returns child
        every { root.text } returns null
        every { root.contentDescription } returns null
        every { child.text } returns "跳过广告"
        every { child.contentDescription } returns null

        val r = rule(MatchType.TEXT, text = listOf("跳过"))
        assertSame(child, matcher.match(root, r))
    }

    @Test
    fun `所有节点都不匹配时返回 null`() {
        val child = mockk<AccessibilityNodeInfo>(relaxed = true)
        every { root.childCount } returns 1
        every { root.getChild(0) } returns child
        every { root.text } returns null
        every { root.contentDescription } returns null
        every { child.text } returns "其他内容"
        every { child.contentDescription } returns null

        val r = rule(MatchType.TEXT, text = listOf("跳过"))
        assertNull(matcher.match(root, r))
    }

    // ---------- 精度护栏（防误点，见开发文档 §5.13）----------

    @Test
    fun `单字符×不命中含乘号的促销文案`() {
        every { root.text } returns "国家补贴×超级补贴"
        every { root.contentDescription } returns null
        val r = rule(MatchType.TEXT, text = listOf("关闭", "×"))
        assertNull(matcher.match(root, r))
    }

    @Test
    fun `单字符×精确匹配独立关闭按钮`() {
        every { root.text } returns "×"
        every { root.contentDescription } returns null
        val r = rule(MatchType.TEXT, text = listOf("×"))
        assertSame(root, matcher.match(root, r))
    }

    @Test
    fun `超长商品标题即含关键词也不命中（长度护栏）`() {
        every { root.text } returns "自营 福临门玉米油6.18L×2, 价格: 134.9元 限时关闭促销"
        every { root.contentDescription } returns null
        val r = rule(MatchType.TEXT, text = listOf("关闭", "×"))
        assertNull(matcher.match(root, r))
    }

    @Test
    fun `短跳过按钮带倒计时仍命中`() {
        every { root.text } returns "跳过 5"
        every { root.contentDescription } returns null
        val r = rule(MatchType.TEXT, text = listOf("跳过"))
        assertSame(root, matcher.match(root, r))
    }

    // ---------- 多候选匹配（§5.42 双跳过按钮场景） ----------

    /** 构造含两个"跳过"子节点的控件树（模拟小蚕开屏双按钮：右上倒计时环 + 右下普通按钮）。 */
    private fun twoSkipChildren(): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo> {
        val child1 = mockk<AccessibilityNodeInfo>(relaxed = true) // 第一个跳过节点（如右上角）
        val child2 = mockk<AccessibilityNodeInfo>(relaxed = true) // 第二个跳过节点（如右下角）
        every { root.childCount } returns 2 // 根有两个子节点
        every { root.getChild(0) } returns child1 // 第 0 个子节点
        every { root.getChild(1) } returns child2 // 第 1 个子节点
        every { root.text } returns null // 根无文本
        every { root.contentDescription } returns null // 根无描述
        every { child1.text } returns "跳过" // 子节点 1 文本
        every { child1.contentDescription } returns null // 子节点 1 无描述
        every { child2.text } returns "跳过" // 子节点 2 文本
        every { child2.contentDescription } returns null // 子节点 2 无描述
        return child1 to child2 // 返回两个子节点
    }

    @Test
    fun `matchAll 收集全部同文案候选节点`() {
        val (child1, child2) = twoSkipChildren() // 构造双跳过按钮树
        val r = rule(MatchType.TEXT, text = listOf("跳过"))
        val hits = matcher.matchAll(root, r) // 多候选匹配
        assertEquals(2, hits.size) // 应收集到两个候选
        assertSame(child1, hits[0]) // DFS 顺序：第一个子节点在前
        assertSame(child2, hits[1]) // 第二个子节点在后
    }

    @Test
    fun `matchAll 遵守 maxResults 上限`() {
        twoSkipChildren() // 构造双跳过按钮树
        val r = rule(MatchType.TEXT, text = listOf("跳过"))
        val hits = matcher.matchAll(root, r, maxResults = 1) // 限制最多收集 1 个
        assertEquals(1, hits.size) // 只收集到一个
        assertSame(root.getChild(0), hits[0]) // 且是 DFS 首个
    }

    @Test
    fun `matchAll 无命中返回空列表`() {
        val child = mockk<AccessibilityNodeInfo>(relaxed = true)
        every { root.childCount } returns 1
        every { root.getChild(0) } returns child
        every { root.text } returns null
        every { root.contentDescription } returns null
        every { child.text } returns "其他内容"
        every { child.contentDescription } returns null

        val r = rule(MatchType.TEXT, text = listOf("跳过"))
        assertTrue(matcher.matchAll(root, r).isEmpty()) // 无命中返回空列表而非 null
    }

    @Test
    fun `match 等价于 matchAll 首个结果（多候选场景）`() {
        val (child1, _) = twoSkipChildren() // 构造双跳过按钮树
        val r = rule(MatchType.TEXT, text = listOf("跳过"))
        assertSame(child1, matcher.match(root, r)) // match 取首个，行为与历史版本一致
        assertSame(child1, matcher.matchAll(root, r).first()) // 与 matchAll 首个结果一致
    }

    @Test
    fun `matchAll OCR 类型返回空列表（由 OcrManager 单独处理）`() {
        val r = rule(MatchType.OCR)
        assertTrue(matcher.matchAll(root, r).isEmpty()) // OCR 路径不走控件树匹配
    }

    @Test
    fun `matchAll 禁用规则返回空列表`() {
        twoSkipChildren() // 构造双跳过按钮树
        val r = rule(MatchType.TEXT, text = listOf("跳过"), enabled = false)
        assertTrue(matcher.matchAll(root, r).isEmpty()) // 禁用规则不参与匹配
    }
}
