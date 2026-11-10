package com.ltt.gkd.util

import com.ltt.gkd.data.rule.MatchTarget
import java.util.regex.Pattern

/**
 * 正则编译工具：根据 [MatchTarget] 的 [MatchTarget.regex] / [MatchTarget.caseInsensitive]
 * 配置，把单个原始字符串编译为 [Pattern]。
 *
 * 抽出此工具避免 [com.ltt.gkd.data.rule.RuleMatcher] 和
 * [com.ltt.gkd.ocr.OcrManager] 重复实现。
 */
object PatternUtils {

    /** 缓存上限：规则热路径反复匹配同一批关键词，避免每次事件都重新编译。 */
    private const val MAX_CACHE = 512

    private data class CacheKey(val raw: String, val flags: Int, val regex: Boolean)

    /** LRU 缓存；Pattern 本身线程安全，可跨线程复用。 */
    private val cache = object : LinkedHashMap<CacheKey, Pattern>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, Pattern>?): Boolean =
            size > MAX_CACHE
    }

    /**
     * 按 [target] 配置编译 [raw] 为正则模式（带 LRU 缓存）。
     *
     * - regex=true：尝试按正则编译；编译失败时降级为字面量匹配，并打 warn 日志
     * - regex=false：用 [Pattern.quote] 转义所有特殊字符，做精确字面量匹配
     *
     * @param raw 原始字符串
     * @param target 提供 regex / caseInsensitive 配置
     */
    fun compile(raw: String, target: MatchTarget): Pattern { // 入口：编译原始字符串为 Pattern
        val flags = if (target.caseInsensitive) Pattern.CASE_INSENSITIVE else 0 // 根据是否忽略大小写设置 flags
        val key = CacheKey(raw, flags, target.regex)
        synchronized(cache) { cache[key] }?.let { return it } // 命中缓存直接返回
        val pattern = if (target.regex) { // 走正则编译分支
            try {
                Pattern.compile(raw, flags) // 按正则语法编译
            } catch (e: Exception) {
                Logger.w("正则编译失败，按字面量处理: $raw", e) // 正则编译失败时降级为字面量匹配，避免因规则错误导致整体不可用
                Pattern.compile(Pattern.quote(raw), flags) // 转义为字面量后重新编译
            }
        } else {
            Pattern.compile(Pattern.quote(raw), flags) // 非正则模式：仍用 Pattern.quote 转义，避免特殊字符
        }
        synchronized(cache) { cache[key] = pattern } // 写入缓存
        return pattern
    }

    /** 文件名/ID 安全化：把非 `[A-Za-z0-9._-]` 字符替换为下划线（多处共用的同一编译结果）。 */
    fun sanitizeFileId(raw: String): String = raw.replace(UNSAFE_FILE_CHARS, "_")

    private val UNSAFE_FILE_CHARS = Regex("[^A-Za-z0-9._-]")
}
