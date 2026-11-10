package com.ltt.gkd.util

/**
 * 订阅来源正则表达式的静态安全校验。
 *
 * `withTimeoutOrNull` 无法中断 CPU 密集的正则匹配（匹配循环不响应协程取消），
 * 因此 ReDoS 防护必须在编译前做静态约束。本地/内置规则不经过此校验。
 */
object RegexGuard {

    /** 单条正则最大长度。 */
    const val MAX_PATTERN_LENGTH = 256

    /** 量化组内部再量化的结构，如 `(a+)+`、`(.*)*`、`(a{2,})+`。 */
    private val NESTED_QUANTIFIER = Regex("""\([^()]*[+*{][^()]*\)[+*{]""")

    /**
     * 校验一条远程正则是否可接受。
     *
     * @param raw 原始正则字符串
     * @return 违规原因；合法返回 null
     */
    fun violation(raw: String): String? {
        if (raw.length > MAX_PATTERN_LENGTH) return "正则过长(${raw.length} > $MAX_PATTERN_LENGTH)"
        if (NESTED_QUANTIFIER.containsMatchIn(raw)) return "疑似嵌套量词"
        return null
    }
}
