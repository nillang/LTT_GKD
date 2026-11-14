package com.ltt.gkd.gesture

/**
 * 点击坐标合法性校验。
 *
 * 为什么需要独立校验：`GestureDescription` 在坐标为负时抛
 * "Path bounds must not be negative"，而坐标来源（控件树 bounds、OCR 回译、
 * 第三方规则里的显式坐标）在旋转、多窗口、越界节点上可能为负或超出屏幕。
 * 校验放在手势入口，避免异常向上传播中断整轮跳过流程。
 */
object GestureBounds {

    /**
     * 坐标是否落在屏幕像素范围内。
     *
     * 边界语义：像素索引区间为 `[0, width-1]`，因此 `x == width` 视为越界。
     *
     * @param x 屏幕 X 坐标
     * @param y 屏幕 Y 坐标
     * @param width 屏幕宽（像素）
     * @param height 屏幕高（像素）
     * @return 坐标有限且落在屏幕内返回 true
     */
    fun isInside(x: Float, y: Float, width: Int, height: Int): Boolean {
        if (!x.isFinite() || !y.isFinite()) return false
        if (width <= 0 || height <= 0) return false
        return x >= 0f && y >= 0f && x < width && y < height
    }

    /** 容器判定阈值：宽占屏比。超过该比例视为卡片/容器而非按钮。 */
    const val MAX_WIDTH_RATIO = 0.85f

    /** 容器判定阈值：高占屏比。 */
    const val MAX_HEIGHT_RATIO = 0.35f

    /**
     * 目标尺寸是否"过大"（视作卡片/容器而非广告按钮）。
     *
     * 广告"跳过/关闭"按钮通常很小；整张商品卡片、banner、列表项往往接近全屏宽且有相当高度，
     * 冒泡点击它们会触发页面跳转（误点）。
     *
     * 纯函数：只做比例判断，便于 JVM 单测覆盖边界（§5.61 从 GestureSimulator 抽出）。
     *
     * @param width 目标宽（像素）
     * @param height 目标高（像素）
     * @param screenWidth 屏幕宽（像素）
     * @param screenHeight 屏幕高（像素）
     * @return 宽占比 ≥ [MAX_WIDTH_RATIO] 且 高占比 ≥ [MAX_HEIGHT_RATIO] 时返回 true
     */
    fun tooLarge(width: Int, height: Int, screenWidth: Int, screenHeight: Int): Boolean {
        if (width <= 0 || height <= 0) return false // 无尺寸不判定为容器（交由上游处理）
        if (screenWidth <= 0 || screenHeight <= 0) return false // 屏幕尺寸异常不拦截
        val wRatio = width.toFloat() / screenWidth // 宽占屏比
        val hRatio = height.toFloat() / screenHeight // 高占屏比
        return wRatio >= MAX_WIDTH_RATIO && hRatio >= MAX_HEIGHT_RATIO // 双条件同时满足才算容器
    }
}
