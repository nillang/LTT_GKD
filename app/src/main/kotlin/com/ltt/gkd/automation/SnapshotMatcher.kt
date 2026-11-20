package com.ltt.gkd.automation

import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleMatcher
import com.ltt.gkd.data.rule.TextMatchGuard

/**
 * 在 UiAutomation 快照上匹配规则（S4 方案 B）。
 *
 * 匹配语义与 [RuleMatcher] 保持一致：
 * - TEXT：text 优先、回退 contentDescription，经 [TextMatchGuard] 精度护栏；
 * - DESC：仅 contentDescription；
 * - ID：viewId 全名或 `:id/短名` 后缀；
 * - OCR：快照通道不支持截图识别，直接返回空。
 *
 * 纯逻辑、无 Android 节点依赖，可在 JVM 单测中覆盖；DFS 顺序由特权侧快照保证。
 */
object SnapshotMatcher {

    /**
     * 单条规则匹配，收集全部命中节点。
     *
     * @param snapshot 特权侧回传的窗口快照
     * @param rule 待匹配规则
     * @param maxResults 最多收集数（默认与 [RuleMatcher] 一致，防异常超大节点树失控）
     * @return 命中节点列表（快照 DFS 顺序）
     */
    fun matchAll(
        snapshot: AutomationSnapshot,
        rule: Rule,
        maxResults: Int = RuleMatcher.DEFAULT_MAX_CANDIDATES
    ): List<AutomationNode> {
        if (!rule.enabled || maxResults <= 0) return emptyList()
        val target = rule.match
        if (target.type == MatchType.OCR) return emptyList() // 快照通道不做 OCR
        val patterns = if (target.type == MatchType.TEXT || target.type == MatchType.DESC) {
            TextMatchGuard.compilePatterns(target)
        } else {
            emptyList()
        }
        val hits = ArrayList<AutomationNode>(maxResults)
        for (node in snapshot.nodes) {
            if (hits.size >= maxResults) break
            if (!node.visible || !node.enabled) continue // 不可见/禁用节点不参与点击
            val hit = when (target.type) {
                MatchType.TEXT -> {
                    val raw = node.text ?: node.desc
                    raw != null && TextMatchGuard.matches(raw, target, patterns)
                }
                MatchType.DESC -> node.desc?.let { TextMatchGuard.matches(it, target, patterns) } ?: false
                MatchType.ID -> node.viewId?.let { vid ->
                    target.ids.any { it == vid || vid.endsWith(":id/$it") }
                } ?: false
                MatchType.OCR -> false
            }
            if (hit) hits.add(node)
        }
        return hits
    }
}
