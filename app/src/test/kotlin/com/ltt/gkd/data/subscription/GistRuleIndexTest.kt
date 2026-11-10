package com.ltt.gkd.data.subscription

import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [GistRuleIndex] 精确 ID 去重单元测试。 */
class GistRuleIndexTest {

    private val ruleSet = RuleSet(
        name = "测试",
        author = "alice",
        rules = listOf(Rule(id = "com.example_splash", name = "示例"))
    )

    @Test
    fun `内容包含规则 ID 时返回作者`() {
        assertEquals("alice", GistRuleIndex.authorIfContains(ruleSet, "com.example_splash"))
    }

    @Test
    fun `仅文件名相似不误判`() {
        assertNull(GistRuleIndex.authorIfContains(ruleSet, "com.example"))
        assertNull(GistRuleIndex.authorIfContains(ruleSet, "splash"))
    }
}
