package com.ltt.gkd.accessibility.scan

import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 漏跳现场记录（方案-跳过引擎重构 §3.5）：开屏窗口结束仍未跳过、且见过广告特征时，
 * 把上/下 25% 区域内的精简节点表写进日志，用来补全规则（如小蚕"数字圆圈"的真实结构）。
 *
 * 配额：同一应用每天最多 [DAILY_LIMIT] 份，计数持久化（进程重启不清零）。
 */
class MissDumpRecorder(private val prefs: SharedPreferences, private val nowMs: () -> Long) {

    private fun today(): String = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date(nowMs()))

    private fun countToday(pkg: String): Int {
        val raw = prefs.getString(KEY_PREFIX + pkg, null) ?: return 0
        val (day, count) = raw.split(':').let { it.getOrNull(0) to it.getOrNull(1)?.toIntOrNull() }
        return if (day == today()) count ?: 0 else 0
    }

    fun shouldDump(pkg: String): Boolean = countToday(pkg) < DAILY_LIMIT

    fun record(pkg: String) {
        prefs.edit().putString(KEY_PREFIX + pkg, "${today()}:${countToday(pkg) + 1}").apply()
    }

    /**
     * 精简节点表：`n=<数量> [文本|描述|ID末段|节点区域|点击目标区域] ...`，单份最多 [MAX_NODES] 个，文本截断 [MAX_TEXT] 字。
     * 只保留上/下 25% 区域内、有 text/desc/viewId 或有可点击祖先（点击目标与自身不同）的节点。
     */
    fun format(pkg: String, views: List<NodeView>, screenH: Int): String {
        val kept = views.asSequence()
            .filter { it.bounds.centerY <= screenH * EDGE_RATIO || it.bounds.centerY >= screenH * (1 - EDGE_RATIO) }
            .filter { it.text != null || it.desc != null || it.viewIdTail != null || it.targetBounds != it.bounds }
            .take(MAX_NODES)
            .toList()
        return "pkg=$pkg n=${kept.size}" + kept.joinToString("") { v ->
            " [${clean(v.text)}|${clean(v.desc)}|${clean(v.viewIdTail)}|${rect(v.bounds)}|${rect(v.targetBounds)}]"
        }
    }

    private fun clean(s: String?): String =
        s?.replace(Regex("[\\r\\n|]"), " ")?.trim()?.take(MAX_TEXT) ?: ""

    private fun rect(r: Rect4) = "${r.left},${r.top},${r.right},${r.bottom}"

    companion object {
        const val DAILY_LIMIT = 3
        const val MAX_NODES = 60
        const val MAX_TEXT = 20
        private const val EDGE_RATIO = 0.25
        private const val KEY_PREFIX = "miss_"
        /** SharedPreferences 文件名。 */
        const val PREFS_NAME = "splash_miss_dump"
    }
}
