package com.ltt.gkd.data.rule

import com.ltt.gkd.util.PatternUtils
import java.util.regex.Pattern

/**
 * 文本匹配精度护栏（纯逻辑，无 Android 依赖）。
 *
 * 供开屏扫描（SkipScanner / SplashCandidates）判定"跳过"文案：
 * - 正则模式（[MatchTarget.regex]=true）：沿用 `find()` 子串匹配，由规则作者自行负责；
 * - 字面量模式：
 *   1. **长度护栏**：广告按钮文案很短，超过 [MAX_LABEL_LEN] 的一律视为商品标题/正文；
 *   2. **单字符精确**：像"×"这种单字符关键词，要求整段文本恰好等于它，
 *      避免把"国家补贴×超级补贴""6.18L×2"里的乘号当成关闭按钮；
 *   3. 多字符关键词仍用包含匹配（如"跳过广告 5"包含"跳过"）。
 */
object TextMatchGuard {

    /** 字面量匹配时节点文本的最大长度：广告按钮文案很短，超过则视为正文/标题不匹配。 */
    const val MAX_LABEL_LEN = 16

    /** 数字/空白/标点/符号：倒计时与分隔符（"5s | 跳过"、"跳过(3)"、"跳过 >"）。 */
    private val NOISE = Regex("[\\p{N}\\p{Z}\\s\\p{P}\\p{S}]")

    /** 按钮文案里允许出现的填充词（长的在前，避免"即可"被"可"拆开）。 */
    // 2026-12-04 审查：补"剩余/倒计时/视频/in"（"剩余5秒 跳过""跳过视频""Skip Ads in 5s"被误拒导致漏跳）
    private val FILLERS = listOf(
        "倒计时", "倒計時", "剩余", "剩餘", "视频", "視頻", "广告", "廣告", "点击", "點擊", "即可",
        "click", "tap", "ads", "ad", "in", "秒", "后", "後", "可", "s"
    )

    /**
     * 严格按钮文案判定：去掉关键词后，剩余部分去掉数字/空白/标点/填充词必须为空。
     *
     * "跳过 5""5秒后可跳过""Skip Ad" 命中；"新电脑为什么要跳过联网"剩下"新电脑为什么要联网"，不命中
     * （真机误点样本：抖音搜索历史被反复点击）。
     */
    internal fun isButtonLabel(s: String, keyword: String, ignoreCase: Boolean, others: List<String> = emptyList()): Boolean {
        val idx = s.indexOf(keyword, ignoreCase = ignoreCase)
        if (idx < 0) return false
        var rest = s.substring(0, idx) + s.substring(idx + keyword.length)
        // 同一规则的其他关键词也可出现（双语按钮"跳过 Skip"），长的先剥离
        others.filter { it.length > 1 }.sortedByDescending { it.length }.forEach { rest = rest.replace(it, "", ignoreCase = true) }
        rest = rest.replace(NOISE, "")
        var changed = true
        while (rest.isNotEmpty() && changed) { // 反复剥离填充词，直到不再变化
            val before = rest
            FILLERS.forEach { rest = rest.replace(it, "", ignoreCase = true) }
            changed = rest != before
        }
        return rest.isEmpty()
    }

    /**
     * 将规则关键词列表编译为正则（带 LRU 缓存，委托 [PatternUtils]）。
     *
     * @param target 提供 regex / caseInsensitive 配置
     */
    fun compilePatterns(target: MatchTarget): List<Pattern> =
        target.text.map { PatternUtils.compile(it, target) }

    /**
     * 文本是否命中规则（带精度护栏）。
     *
     * @param raw 节点文本（text 或 contentDescription）
     * @param target 匹配目标（提供关键词列表、regex、大小写配置）
     * @param patterns 预编译的正则（仅 regex 模式使用；非正则模式可传空列表）
     * @return 是否命中
     */
    fun matches(
        raw: CharSequence,
        target: MatchTarget,
        patterns: List<Pattern> = emptyList()
    ): Boolean {
        val s = raw.toString().trim() // 去空白
        if (s.isEmpty()) return false // 空文本不匹配
        if (target.regex) return patterns.any { it.matcher(s).find() } // 正则模式：沿用子串查找
        if (s.length > MAX_LABEL_LEN) return false // 长度护栏：过长文本非按钮，跳过
        val ignoreCase = target.caseInsensitive // 是否忽略大小写
        return target.text.any { kw -> // 遍历关键词
            val k = kw.trim() // 去空白
            when {
                k.isEmpty() -> false // 空关键词忽略
                k.length == 1 -> s.equals(k, ignoreCase = ignoreCase) // 单字符：整段精确相等（防乘号误命中）
                else -> isButtonLabel(s, k, ignoreCase, target.text.map { it.trim() }) // 多字符：严格按钮文案（2026-12-03 取代包含匹配）
            }
        }
    }
}
