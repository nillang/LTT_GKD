package com.ltt.gkd.data.launch

/**
 * 开屏广告信号判定（纯函数）。
 *
 * 用途是修正"未跳过"统计口径：旧逻辑只要存在规则就记"未跳过"，
 * 把"没有广告的普通首页"也算成失败（真机 1000 条记录中 854 条 NOT_SKIPPED）。
 * 只有控件树本身出现广告特征（倒计时、"跳过/关闭广告"等）时才算"有广告但未跳过"。
 */
object AdSignalDetector {

    /** 广告信号强度。 */
    enum class Signal {
        /** 控件树出现跳过/关闭/广告/倒计时特征。 */
        PRESENT,

        /** 控件树有正常文本但无任何广告特征。 */
        ABSENT,

        /** 控件树为空或无法取得文本，不能下结论。 */
        UNKNOWN
    }

    private val COUNTDOWN_PATTERNS = listOf(
        Regex("""\d+\s*[sS]"""),
        Regex("""\d+\s*秒"""),
        Regex("""\d{1,3}""")
    )

    private val AD_KEYWORDS = listOf("跳过", "关闭广告", "广告", "skip", "sponsored", "advertisement")

    /**
     * 根据控件树文本判定本次是否为开屏广告窗口。
     *
     * @param texts 当前窗口的节点文本/描述集合（允许 null 与空白项）
     * @return 广告信号；文本集合为空返回 [Signal.UNKNOWN]
     */
    fun detect(texts: Collection<CharSequence?>): Signal {
        val normalized = texts.mapNotNull { it?.toString()?.trim()?.lowercase() }.filter { it.isNotEmpty() }
        if (normalized.isEmpty()) return Signal.UNKNOWN
        val hasAdCue = normalized.any { text ->
            AD_KEYWORDS.any { text.contains(it) } || COUNTDOWN_PATTERNS.any { it.containsMatchIn(text) }
        }
        return if (hasAdCue) Signal.PRESENT else Signal.ABSENT
    }
}
