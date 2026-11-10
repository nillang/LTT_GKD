package com.ltt.gkd.data.subscription

import com.ltt.gkd.data.rule.RuleSet

/**
 * Gist 上传去重的规则索引。
 *
 * 旧实现按"文件名包含 ruleId"判断已存在：文件名只是展示用标签，
 * 可能出现误判（文件名含相似 ID）与漏判（文件重命名后不含 ID）。
 * 改为解析文件内容并按规则 ID 精确比对。
 */
object GistRuleIndex {

    /**
     * 判断规则集是否包含指定规则 ID，包含时返回该规则集作者。
     *
     * @param ruleSet 已解析的规则集
     * @param ruleId 待查规则 ID
     * @return 包含时返回作者（可能为空串）；不包含返回 null
     */
    fun authorIfContains(ruleSet: RuleSet, ruleId: String): String? =
        if (ruleSet.rules.any { it.id == ruleId }) ruleSet.author else null
}
