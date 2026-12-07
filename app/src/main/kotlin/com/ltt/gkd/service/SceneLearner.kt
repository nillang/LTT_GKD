package com.ltt.gkd.service

/**
 * 自动学习"会移除无障碍"的前台场景（2026-12-04，跨品牌）。
 *
 * 各品牌安全中心在哪些界面移除无障碍各不相同（vivo i管家：设置/支付应用；其他品牌待实机），
 * 手写清单无法覆盖。每次服务被移出启用列表时记录当时的前台应用，同一应用累计 [THRESHOLD] 次即学会，
 * 并入 ProtectedScenes：在该应用内不再写回，离开即写回（FreezeProbe）。
 *
 * 按写回结果降级（2026-12-07）：被移除不等于"写回也会被删"。微信等支付类社交应用只在进入支付页时
 * 移除一次，学会后在其中等待 30~45 秒才写回，而真机写回 42 次有 27 次撑过 60 秒。因此学会的应用
 * 记录最近 [OUTCOME_WINDOW] 次写回结果，存活达 [DEMOTE_SURVIVALS] 次即降级（不再受保护），
 * 降级保持 [TTL_MS]，期满可重新学习。
 *
 * 纯逻辑（不依赖 Android），持久化由 [LearnedScenes] 负责。非线程安全，调用方加锁。
 */
class SceneLearner {
    private class Entry(
        var count: Int,
        var lastAt: Long,
        var outcomes: String = "", // 最近的写回结果，'1' 存活 / '0' 再被移除，最多 OUTCOME_WINDOW 位
        var demotedAt: Long = 0L // 降级时间，0 表示未降级
    ) {
        fun demoted(now: Long) = demotedAt > 0L && now - demotedAt <= TTL_MS
    }

    private val entries = LinkedHashMap<String, Entry>() // 按最近出现排序（访问即移到末尾）

    /**
     * 记录一次移除；返回 true 表示该应用本次刚好达到阈值（新学会）。
     *
     * 同一次停留只算一次（审查）：写回 → 再被移除会在一次停留里连续断开多次，
     * 距上次记录不足 [VISIT_GAP_MS] 视为同一次停留，只顺延时间不计数。
     * 降级期内照常计数，但不会重新学会。
     */
    fun record(pkg: String, now: Long): Boolean {
        val prev = entries.remove(pkg)?.takeIf { now - it.lastAt <= TTL_MS }
        val e = prev ?: Entry(0, now)
        if (e.demotedAt > 0L && !e.demoted(now)) { // 降级期满：从头学习
            e.demotedAt = 0L
            e.count = 0
            e.outcomes = ""
        }
        val sameVisit = prev != null && now - prev.lastAt < VISIT_GAP_MS
        if (!sameVisit) e.count++
        e.lastAt = now
        entries[pkg] = e
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first()) // 淘汰最久未出现
        return !sameVisit && e.count == THRESHOLD && !e.demoted(now)
    }

    /**
     * 记录一次在已学会场景内写回的结果；返回 true 表示本次刚好降级。
     * 未学会（或已降级）的应用不记录。
     */
    fun recordOutcome(pkg: String, survived: Boolean, now: Long): Boolean {
        val e = entries[pkg] ?: return false
        if (!isLearned(e, now)) return false
        e.outcomes = (e.outcomes + if (survived) '1' else '0').takeLast(OUTCOME_WINDOW)
        if (e.outcomes.count { it == '1' } < DEMOTE_SURVIVALS) return false
        e.demotedAt = now
        e.outcomes = ""
        return true
    }

    /** 当前已学会、未过期且未降级的应用。 */
    fun learned(now: Long): Set<String> = entries.filter { (_, e) -> isLearned(e, now) }.keys

    private fun isLearned(e: Entry, now: Long) =
        e.count >= THRESHOLD && now - e.lastAt <= TTL_MS && !e.demoted(now)

    /** 持久化格式：`包名|次数|时间|结果|降级时间;…`（包名不含 | 与 ;；兼容旧版前三段）。 */
    fun serialize(): String = entries.entries.joinToString(";") { (p, e) ->
        "$p|${e.count}|${e.lastAt}|${e.outcomes}|${e.demotedAt}"
    }

    companion object {
        const val THRESHOLD = 3 // 2026-12-04 真机：抖音因排查工具偶发断开 2 次，门槛 2 会误学
        const val TTL_MS = 30L * 24 * 60 * 60 * 1000 // 30 天未再出现即遗忘（系统更新后规则可能变化）
        const val MAX_ENTRIES = 50
        const val VISIT_GAP_MS = 10L * 60 * 1000 // 同一次停留的判定间隔
        const val OUTCOME_WINDOW = 3 // 只看最近几次写回
        const val DEMOTE_SURVIVALS = 2 // 窗口内存活次数达到即降级

        fun parse(text: String?): SceneLearner {
            val l = SceneLearner()
            text.orEmpty().split(';').forEach { item ->
                val parts = item.split('|')
                if ((parts.size != 3 && parts.size != 5) || parts[0].isBlank()) return@forEach
                val count = parts[1].toIntOrNull() ?: return@forEach
                val at = parts[2].toLongOrNull() ?: return@forEach
                val outcomes = parts.getOrNull(3).orEmpty().filter { it == '0' || it == '1' }.takeLast(OUTCOME_WINDOW)
                val demotedAt = parts.getOrNull(4)?.toLongOrNull() ?: 0L
                l.entries[parts[0]] = Entry(count, at, outcomes, demotedAt)
            }
            return l
        }
    }
}
