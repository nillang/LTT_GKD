package com.ltt.gkd.service

/**
 * 自动学习"会移除无障碍"的前台场景（2026-12-04，跨品牌）。
 *
 * 各品牌安全中心在哪些界面移除无障碍各不相同（vivo i管家：设置/支付应用；其他品牌待实机），
 * 手写清单无法覆盖。每次服务被移出启用列表时记录当时的前台应用，同一应用累计 [THRESHOLD] 次即学会，
 * 并入 ProtectedScenes：在该应用内不再写回，离开即写回（FreezeProbe）。
 *
 * 纯逻辑（不依赖 Android），持久化由 [LearnedScenes] 负责。非线程安全，调用方加锁。
 */
class SceneLearner {
    private class Entry(var count: Int, var lastAt: Long)

    private val entries = LinkedHashMap<String, Entry>() // 按最近出现排序（访问即移到末尾）

    /**
     * 记录一次移除；返回 true 表示该应用本次刚好达到阈值（新学会）。
     *
     * 同一次停留只算一次（审查）：写回 → 再被移除会在一次停留里连续断开多次，
     * 距上次记录不足 [VISIT_GAP_MS] 视为同一次停留，只顺延时间不计数。
     */
    fun record(pkg: String, now: Long): Boolean {
        val prev = entries.remove(pkg)?.takeIf { now - it.lastAt <= TTL_MS }
        val e = prev ?: Entry(0, now)
        val sameVisit = prev != null && now - prev.lastAt < VISIT_GAP_MS
        if (!sameVisit) e.count++
        e.lastAt = now
        entries[pkg] = e
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first()) // 淘汰最久未出现
        return !sameVisit && e.count == THRESHOLD
    }

    /** 当前已学会且未过期的应用。 */
    fun learned(now: Long): Set<String> =
        entries.filter { (_, e) -> e.count >= THRESHOLD && now - e.lastAt <= TTL_MS }.keys

    /** 持久化格式：`包名|次数|时间;…`（包名不含 | 与 ;）。 */
    fun serialize(): String = entries.entries.joinToString(";") { (p, e) -> "$p|${e.count}|${e.lastAt}" }

    companion object {
        const val THRESHOLD = 3 // 2026-12-04 真机：抖音因排查工具偶发断开 2 次，门槛 2 会误学
        const val TTL_MS = 30L * 24 * 60 * 60 * 1000 // 30 天未再出现即遗忘（系统更新后规则可能变化）
        const val MAX_ENTRIES = 50
        const val VISIT_GAP_MS = 10L * 60 * 1000 // 同一次停留的判定间隔

        fun parse(text: String?): SceneLearner {
            val l = SceneLearner()
            text.orEmpty().split(';').forEach { item ->
                val parts = item.split('|')
                if (parts.size != 3 || parts[0].isBlank()) return@forEach
                val count = parts[1].toIntOrNull() ?: return@forEach
                val at = parts[2].toLongOrNull() ?: return@forEach
                l.entries[parts[0]] = Entry(count, at)
            }
            return l
        }
    }
}
