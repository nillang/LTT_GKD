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
}
