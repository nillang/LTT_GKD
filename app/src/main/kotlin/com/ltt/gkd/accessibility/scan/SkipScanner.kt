package com.ltt.gkd.accessibility.scan

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.ltt.gkd.action.ActionExecutor
import com.ltt.gkd.data.rule.MatchTarget
import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.TextMatchGuard
import com.ltt.gkd.gesture.GestureSimulator
import com.ltt.gkd.util.NodeUtils
import kotlinx.coroutines.delay

/** 一轮扫描的结果。 */
sealed class ScanOutcome {
    /** 已点击且复核确认广告关闭/窗口切走。 */
    data class Skipped(val rule: Rule, val matchedText: String?, val category: Category) : ScanOutcome()

    /** 未点击或点击未生效。 */
    data class NoHit(val adSignal: Boolean) : ScanOutcome()
}

/**
 * 单轮开屏扫描（方案-跳过引擎重构 §3.2~§3.4）。
 *
 * 顺序：A 跳过文案（任意位置）→ C 只有描述/ID（预算慢路径，≥1500ms）→ B 数字倒计时（≥800ms，需确认递减 + 广告特征）。
 * 点击：执行规则动作 → 600ms 复核 → 未关闭则对同一目标改用手势再点一次 → 仍未关闭则本次开屏不再点该位置。
 *
 * 不持有窗口根；查询到的节点在本轮结束时统一回收。实例按无障碍服务生命周期复用，换应用时调 [onNewLaunch]。
 *
 * @param slowPath 预算慢路径（默认 400ms / 300 节点的广度遍历），测试可替换
 */
class SkipScanner(
    private val service: AccessibilityService,
    private val executor: ActionExecutor,
    private val gesture: GestureSimulator,
    private val slowPath: (AccessibilityNodeInfo, (NodeView) -> Boolean) -> List<QueriedNode> = { root, keep ->
        BudgetedDfs.collect(root, SLOW_PATH_DEADLINE_MS, SLOW_PATH_MAX_NODES, SystemClock::uptimeMillis, keep)
    }
) {
    private val tracker = CountdownTracker()
    private val failedTargets = HashSet<Rect4>()
    @Volatile private var slowRuns = 0
    @Volatile private var adChecked = false

    /** 本次开屏是否见过广告特征（漏跳现场记录的前提）。 */
    @Volatile
    var sawAdSignal = false
        private set

    /** 换应用（新的一次开屏）时清空本次开屏的全部状态。 */
    @Synchronized
    fun onNewLaunch() {
        tracker.reset()
        failedTargets.clear()
        slowRuns = 0
        adChecked = false
        sawAdSignal = false
    }

    /**
     * @param rules 当前开屏窗口内生效的候选规则（已按应用过滤）
     * @param elapsedMs 距进入前台的毫秒数
     * @param beat 是否开屏节拍触发：数字查询（9 次 IPC）只在节拍做，事件触发的扫描只查跳过文案（G1 单轮 ≤150ms）
     */
    suspend fun scan(
        root: AccessibilityNodeInfo,
        pkg: String,
        rules: List<Rule>,
        elapsedMs: Long,
        screenW: Int,
        screenH: Int,
        beat: Boolean = true
    ): ScanOutcome {
        val textRules = rules.filter { (it.match.type == MatchType.TEXT || it.match.type == MatchType.DESC) && !it.match.regex }
        val fallbackRule = rules.filter { it.match.type != MatchType.OCR }.minByOrNull { it.priority } ?: return ScanOutcome.NoHit(sawAdSignal)
        val held = ArrayList<QueriedNode>() // 本轮查询到的全部节点，结束时统一回收
        try {
            // ---------- A：跳过文案（快速查询，任意位置） ----------
            val byText = FastQuery.byTexts(root, textRules.flatMap { it.match.text }).also(held::addAll)
            val a = byText.mapNotNull { q ->
                if (!usable(q.view, screenW, screenH)) return@mapNotNull null
                val rule = textRules.filter { labelMatches(q.view, it) }.maxByOrNull { it.priority } ?: return@mapNotNull null
                q to rule
            }.sortedByDescending { it.second.priority }
            for (r in rules.filter { it.match.type == MatchType.ID }) { // ID 规则（订阅规则可能有）
                if (a.isNotEmpty()) break
                val q = FastQuery.byViewIds(root, FastQuery.fullViewIds(pkg, r.match.ids)).also(held::addAll)
                    .firstOrNull { usable(it.view, screenW, screenH) }
                if (q != null) return click(pkg, q, r, Category.A_LABEL)
            }
            if (a.isNotEmpty()) {
                sawAdSignal = true
                val (q, rule) = a.first()
                return click(pkg, q, rule, Category.A_LABEL)
            }

            // ---------- C：只有描述 / ID（预算慢路径） ----------
            if (elapsedMs >= SLOW_PATH_AFTER_MS && slowRuns < SLOW_PATH_MAX_RUNS) {
                slowRuns++
                checkAdSignal(root)
                val target = MatchTarget(text = textRules.flatMap { it.match.text })
                // 正则规则（订阅可能有）无法走系统文本查找，只在慢路径逐节点匹配（审查 2026-12-04）
                val regexRules = rules.filter { (it.match.type == MatchType.TEXT || it.match.type == MatchType.DESC) && it.match.regex }
                val patterns = regexRules.associateWith { TextMatchGuard.compilePatterns(it.match) }
                val regexHit = { v: NodeView ->
                    regexRules.filter { r -> listOfNotNull(v.text, v.desc).any { TextMatchGuard.matches(it, r.match, patterns.getValue(r)) } }
                        .maxByOrNull { it.priority }
                }
                val c = slowPath(root) { v ->
                    usable(v, screenW, screenH) && SplashCandidates.inCorner(v, screenW, screenH) &&
                        (SplashCandidates.isIdHint(v) || (v.desc != null && TextMatchGuard.matches(v.desc, target)) || regexHit(v) != null)
                }.also(held::addAll)
                c.firstOrNull()?.let { return click(pkg, it, regexHit(it.view) ?: fallbackRule, Category.C_DESC_OR_ID) }
            }

            // ---------- B：数字倒计时（需确认递减 + 广告特征） ----------
            if (beat && elapsedMs >= COUNTDOWN_AFTER_MS) {
                val digits = FastQuery.byTexts(root, DIGITS).also(held::addAll)
                for (q in digits) {
                    if (!usable(q.view, screenW, screenH) || !SplashCandidates.inCorner(q.view, screenW, screenH)) continue
                    val value = SplashCandidates.countdownValue(q.view) ?: continue
                    if (!tracker.observe(q.view, value, elapsedMs)) continue
                    val idHint = q.view.viewIdTail?.lowercase()?.let { id -> AD_ID_HINTS.any { it in id } } == true
                    if (idHint || checkAdSignal(root)) return click(pkg, q, fallbackRule, Category.B_COUNTDOWN)
                }
            }
            return ScanOutcome.NoHit(sawAdSignal)
        } finally {
            held.forEach { NodeUtils.safeRecycle(it.node) }
        }
    }

    /** 安全闸 + 本次开屏未失败过的位置。 */
    private fun usable(v: NodeView, w: Int, h: Int): Boolean =
        SplashCandidates.passesSafety(v, w, h) && v.targetBounds !in failedTargets

    private fun labelMatches(v: NodeView, rule: Rule): Boolean = when (rule.match.type) {
        MatchType.DESC -> v.desc != null && TextMatchGuard.matches(v.desc, rule.match)
        else -> SplashCandidates.classifyLabel(v, rule.match)
    }

    /** 广告特征：每次开屏最多查询一次（4 次应用内查找）。 */
    private fun checkAdSignal(root: AccessibilityNodeInfo): Boolean {
        if (!adChecked) {
            adChecked = true
            if (FastQuery.anyText(root, AD_KEYWORDS)) sawAdSignal = true
        }
        return sawAdSignal
    }

    /** 点击 → 复核 → 第二次机会（同一目标改用手势）→ 再复核。 */
    private suspend fun click(pkg: String, q: QueriedNode, rule: Rule, category: Category): ScanOutcome {
        val text = q.view.text ?: q.view.desc
        // 点击前确认前台仍是目标应用：CLICK_NODE 语义点击失败会回退坐标手势，前台已切走时会点到别的应用上（§5.40 D1）
        if (!foregroundIs(pkg)) return ScanOutcome.NoHit(sawAdSignal)
        executor.execute(rule.action, q.node)
        delay(VERIFY_DELAY_MS)
        if (closed(pkg, q)) return ScanOutcome.Skipped(rule, text, category)
        val t = q.view.targetBounds
        gesture.tapAt(Rect(t.left, t.top, t.right, t.bottom))
        delay(VERIFY_DELAY_MS)
        if (closed(pkg, q)) return ScanOutcome.Skipped(rule, text, category)
        synchronized(this) { failedTargets.add(t) }
        return ScanOutcome.NoHit(sawAdSignal)
    }

    private fun foregroundIs(pkg: String): Boolean {
        val w = service.rootInActiveWindow ?: return false
        return try {
            w.packageName?.toString() == pkg
        } finally {
            NodeUtils.safeRecycle(w)
        }
    }

    /** 窗口已切走 / 无窗口 / 节点已不存在或不可见 = 广告已关闭。 */
    private fun closed(pkg: String, q: QueriedNode): Boolean {
        val w = service.rootInActiveWindow ?: return true
        try {
            if (w.packageName?.toString() != pkg) return true
        } finally {
            NodeUtils.safeRecycle(w)
        }
        val alive = runCatching { q.node.refresh() }.getOrDefault(false)
        return !alive || !q.node.isVisibleToUser
    }

    companion object {
        const val VERIFY_DELAY_MS = 600L
        const val COUNTDOWN_AFTER_MS = 800L
        const val SLOW_PATH_AFTER_MS = 1500L
        const val SLOW_PATH_MAX_RUNS = 2
        const val SLOW_PATH_DEADLINE_MS = 400L
        const val SLOW_PATH_MAX_NODES = 300
        val DIGITS = (1..9).map { it.toString() }
        val AD_KEYWORDS = listOf("广告", "Ad", "摇一摇", "扭动")
        private val AD_ID_HINTS = listOf("skip", "jump", "count")
    }
}
