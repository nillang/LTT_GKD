package com.ltt.gkd.automation

import com.ltt.gkd.data.rule.MatchTarget
import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SnapshotMatcher 单元测试（S4 快照通道）。
 *
 * 覆盖与 [com.ltt.gkd.data.rule.RuleMatcherTest] 等价的纯逻辑用例，
 * 保证无障碍通道与 UiAutomation 快照通道的匹配语义一致。
 */
class SnapshotMatcherTest {

    private fun node(
        index: Int = 0,
        text: String? = null,
        desc: String? = null,
        viewId: String? = null,
        clickable: Boolean = false,
        enabled: Boolean = true,
        visible: Boolean = true
    ) = AutomationNode(
        index = index,
        text = text,
        desc = desc,
        viewId = viewId,
        l = 0, t = 0, r = 100, b = 50,
        clickable = clickable,
        enabled = enabled,
        visible = visible
    )

    private fun snapshot(vararg nodes: AutomationNode) = AutomationSnapshot(
        pkg = "com.demo",
        cls = "SplashActivity",
        width = 1080,
        height = 2400,
        nodes = nodes.toList()
    )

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
        match = MatchTarget(type, text, ids, regex, caseInsensitive)
    )

    @Test
    fun `TEXT 命中 text 属性`() {
        val snap = snapshot(node(text = "点击跳过广告"))
        val hits = SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("跳过广告")))
        assertEquals(1, hits.size)
    }

    @Test
    fun `TEXT 在 text 为 null 时回退 contentDescription`() {
        val snap = snapshot(node(desc = "跳过广告"))
        val hits = SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("跳过广告")))
        assertEquals(1, hits.size)
    }

    @Test
    fun `TEXT 大小写不敏感`() {
        val snap = snapshot(node(text = "Click SKIP AD"))
        val hits = SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("skip")))
        assertEquals(1, hits.size)
    }

    @Test
    fun `TEXT 多个关键词任一命中`() {
        val snap = snapshot(node(text = "关闭"))
        val hits = SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("跳过", "关闭")))
        assertEquals(1, hits.size)
    }

    @Test
    fun `单字符×不命中含乘号的促销文案`() {
        val snap = snapshot(node(text = "国家补贴×超级补贴"))
        val hits = SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("关闭", "×")))
        assertTrue(hits.isEmpty())
    }

    @Test
    fun `单字符×精确匹配独立关闭按钮`() {
        val snap = snapshot(node(text = "×"))
        val hits = SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("×")))
        assertEquals(1, hits.size)
    }

    @Test
    fun `超长商品标题含关键词也不命中（长度护栏）`() {
        val snap = snapshot(node(text = "自营 福临门玉米油6.18L×2, 价格: 134.9元 限时关闭促销"))
        val hits = SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("关闭", "×")))
        assertTrue(hits.isEmpty())
    }

    @Test
    fun `DESC 仅匹配 contentDescription，不回退 text`() {
        val snap = snapshot(node(text = "跳过广告", desc = null))
        val hits = SnapshotMatcher.matchAll(snap, rule(MatchType.DESC, text = listOf("跳过广告")))
        assertTrue(hits.isEmpty())
    }

    @Test
    fun `ID 精确与短名后缀均匹配`() {
        val snap = snapshot(
            node(index = 0, viewId = "com.tencent.mm:id/skip_btn"),
            node(index = 1, viewId = "com.x:id/close")
        )
        assertEquals(
            1,
            SnapshotMatcher.matchAll(snap, rule(MatchType.ID, ids = listOf("com.tencent.mm:id/skip_btn"))).size
        )
        assertEquals(1, SnapshotMatcher.matchAll(snap, rule(MatchType.ID, ids = listOf("close"))).size)
    }

    @Test
    fun `OCR 类型始终返回空列表`() {
        val snap = snapshot(node(text = "跳过"))
        assertTrue(SnapshotMatcher.matchAll(snap, rule(MatchType.OCR)).isEmpty())
    }

    @Test
    fun `禁用规则返回空列表`() {
        val snap = snapshot(node(text = "跳过"))
        assertTrue(SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("跳过"), enabled = false)).isEmpty())
    }

    @Test
    fun `不可见或禁用节点不参与匹配`() {
        val snap = snapshot(
            node(index = 0, text = "跳过", visible = false),
            node(index = 1, text = "跳过", enabled = false),
            node(index = 2, text = "跳过")
        )
        val hits = SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("跳过")))
        assertEquals(1, hits.size)
        assertEquals(2, hits.first().index)
    }

    @Test
    fun `matchAll 收集多个候选并遵守上限`() {
        val snap = snapshot(
            node(index = 0, text = "跳过"),
            node(index = 1, text = "跳过"),
            node(index = 2, text = "跳过")
        )
        assertEquals(3, SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("跳过"))).size)
        assertEquals(2, SnapshotMatcher.matchAll(snap, rule(MatchType.TEXT, text = listOf("跳过")), maxResults = 2).size)
    }
}
