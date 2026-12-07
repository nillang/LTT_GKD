package com.ltt.gkd.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动学习会移除无障碍的场景（2026-12-04，跨品牌）：
 * 同一前台应用里被移除累计达阈值（3 次）即学会；过期遗忘；持久化往返不丢。
 */
class SceneLearnerTest {

    private val visit = SceneLearner.VISIT_GAP_MS

    /** 模拟 [times] 次不同的停留（相隔一个停留间隔）各被移除一次。 */
    private fun SceneLearner.hit(pkg: String, times: Int, at: Long = 0L) = repeat(times) { record(pkg, at + it * visit) }

    @Test
    fun `同一应用被移除三次才学会`() {
        val l = SceneLearner()
        assertFalse(l.record("com.miui.securitycenter", 0L))
        assertFalse(l.record("com.miui.securitycenter", visit)) // 真机：抖音因排查工具偶发 2 次，不应学会
        assertEquals(emptySet<String>(), l.learned(visit + 1))
        assertTrue(l.record("com.miui.securitycenter", 2 * visit))
        assertEquals(setOf("com.miui.securitycenter"), l.learned(2 * visit + 1))
    }

    /** 审查：一次停留里写回→再被移除会连续断开多次，不能一次停留就学会。 */
    @Test
    fun `同一次停留内多次移除只算一次`() {
        val l = SceneLearner()
        repeat(5) { l.record("com.ss.android.ugc.aweme", it * 10_000L) } // 1 分钟内被移除 5 次
        assertEquals(emptySet<String>(), l.learned(60_000L))
    }

    @Test
    fun `不同应用各自计数`() {
        val l = SceneLearner()
        l.hit("a", 2)
        l.hit("b", 2)
        assertEquals(emptySet<String>(), l.learned(10L))
    }

    @Test
    fun `超过保留期遗忘`() {
        val l = SceneLearner()
        l.hit("a", 3)
        assertEquals(emptySet<String>(), l.learned(2 * visit + SceneLearner.TTL_MS + 10))
    }

    @Test
    fun `过期后重新计数`() {
        val l = SceneLearner()
        l.hit("a", 2)
        assertFalse(l.record("a", visit + SceneLearner.TTL_MS + 10)) // 旧计数已过期，从 1 重新算
        assertEquals(emptySet<String>(), l.learned(visit + SceneLearner.TTL_MS + 10))
    }

    @Test
    fun `条目数有上限，淘汰最久未出现的`() {
        val l = SceneLearner()
        repeat(SceneLearner.MAX_ENTRIES + 5) { i -> l.hit("p$i", 3, i * 10L) }
        val learned = l.learned(3 * visit)
        assertEquals(SceneLearner.MAX_ENTRIES, learned.size)
        assertTrue("p0" !in learned)
    }

    @Test
    fun `序列化往返保持学习结果`() {
        val l = SceneLearner()
        l.hit("com.huawei.systemmanager", 3)
        val back = SceneLearner.parse(l.serialize())
        assertEquals(setOf("com.huawei.systemmanager"), back.learned(3 * visit))
    }

    @Test
    fun `损坏的持久化内容忽略不崩`() {
        assertEquals(emptySet<String>(), SceneLearner.parse("垃圾|x|;;a|b").learned(0L))
    }

    // —— 按写回结果降级（2026-12-07 真机：微信被学会后在其中写回 42 次有 27 次撑过 60 秒）——

    private val t0 = 2 * visit + 1 // 学会之后的时刻

    @Test
    fun `写回多数存活即降级，不再受保护`() {
        val l = SceneLearner()
        l.hit("com.tencent.mm", 3)
        assertFalse(l.recordOutcome("com.tencent.mm", survived = true, now = t0))
        assertTrue(l.recordOutcome("com.tencent.mm", survived = true, now = t0 + 1))
        assertEquals(emptySet<String>(), l.learned(t0 + 2))
    }

    @Test
    fun `写回多被再次移除则保持学会`() {
        val l = SceneLearner()
        l.hit("com.vivo.wallet", 3)
        assertFalse(l.recordOutcome("com.vivo.wallet", survived = false, now = t0))
        assertFalse(l.recordOutcome("com.vivo.wallet", survived = false, now = t0 + 1))
        assertFalse(l.recordOutcome("com.vivo.wallet", survived = true, now = t0 + 2))
        assertEquals(setOf("com.vivo.wallet"), l.learned(t0 + 3))
    }

    @Test
    fun `只看最近三次结果`() {
        val l = SceneLearner()
        l.hit("a", 3)
        l.recordOutcome("a", false, t0)
        l.recordOutcome("a", false, t0 + 1)
        assertFalse(l.recordOutcome("a", true, t0 + 2)) // 窗口 [否,否,是]
        assertTrue(l.recordOutcome("a", true, t0 + 3)) // 窗口 [否,是,是]
    }

    @Test
    fun `未学会的应用不记录结果`() {
        val l = SceneLearner()
        l.hit("a", 2)
        assertFalse(l.recordOutcome("a", true, t0))
        assertFalse(l.recordOutcome("a", true, t0 + 1))
        assertTrue(l.record("a", 2 * visit)) // 结果未计入，第三次停留照常学会
        assertEquals(setOf("a"), l.learned(2 * visit + 1))
    }

    @Test
    fun `降级后再被移除不会重新学会`() {
        val l = SceneLearner()
        l.hit("a", 3)
        l.recordOutcome("a", true, t0)
        l.recordOutcome("a", true, t0 + 1)
        l.hit("a", 5, t0 + visit)
        assertEquals(emptySet<String>(), l.learned(t0 + 6 * visit))
    }

    @Test
    fun `降级超过保留期后可重新学会`() {
        val l = SceneLearner()
        l.hit("a", 3)
        l.recordOutcome("a", true, t0)
        l.recordOutcome("a", true, t0 + 1)
        val later = t0 + 1 + SceneLearner.TTL_MS + 10
        l.hit("a", 3, later)
        assertEquals(setOf("a"), l.learned(later + 2 * visit + 1))
    }

    @Test
    fun `序列化往返保持降级与结果`() {
        val l = SceneLearner()
        l.hit("a", 3)
        l.hit("b", 3)
        l.recordOutcome("a", true, t0)
        l.recordOutcome("a", true, t0 + 1) // a 降级
        l.recordOutcome("b", true, t0 + 2) // b 只差一次
        val back = SceneLearner.parse(l.serialize())
        assertEquals(setOf("b"), back.learned(t0 + 3))
        assertTrue(back.recordOutcome("b", true, t0 + 4))
    }

    @Test
    fun `兼容旧版三段持久化格式`() {
        assertEquals(setOf("com.tencent.mm"), SceneLearner.parse("com.tencent.mm|3|0").learned(10L))
    }
}
