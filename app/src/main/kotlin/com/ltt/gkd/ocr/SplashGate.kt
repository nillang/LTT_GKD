package com.ltt.gkd.ocr

/**
 * 开屏窗口预判。
 *
 * OCR 成本高（截图 + MLKit），实测 2416 次启动/天中约 550 次真正全屏识别。
 * 在进入 OCR 前先用控件树特征判断“当前是否可能是开屏广告窗口”：
 * 只有存在大面积可点击节点、且窗口内容稀疏（开屏页典型特征）才允许全屏识别。
 * 纯函数，便于单测；不依赖 Activity 名或包名白名单。
 */
object SplashGate {

    /** 判定结果。 */
    enum class Decision {
        /** 允许 OCR（含全屏）。 */
        OCR,

        /** 只允许 OCR 已有候选区域/不做全屏。 */
        SKIP_FULL_SCREEN,

        /** 不触发 OCR。 */
        SKIP
    }

    /**
     * 依据控件树规模判断是否值得 OCR。
     *
     * @param nodeCount 当前窗口可达节点数
     * @param clickableCount 可点击节点数
     * @param hasWebView 是否含 WebView/视频播放器类节点（开屏广告常见）
     * @return 预判结果
     */
    fun decide(nodeCount: Int, clickableCount: Int, hasWebView: Boolean): Decision {
        if (nodeCount <= 0) return Decision.SKIP
        // 内容密集（如信息流首页）时 OCR 只会误识别正文，直接跳过
        if (nodeCount > 60) return Decision.SKIP
        // 开屏页通常节点稀疏但至少有一个可点击关闭/跳过控件
        if (clickableCount in 1..8) return Decision.OCR
        // 无 WebView 且没有任何可点击节点，说明不是开屏广告
        return if (hasWebView) Decision.SKIP_FULL_SCREEN else Decision.SKIP
    }
}
