package com.ltt.gkd.util

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 控件树相关工具：可点击祖先、节点中心、安全回收。
 *
 * 重要：调用方应在使用完 [AccessibilityNodeInfo] 后调用 [recycle]，
 * 但 Android 11+ 起 recycle 是 no-op，这里仍保留以便旧版本稳定。
 */
object NodeUtils {

    /**
     * 在节点中递归查找包含任意 [keywords] 的可点击祖先（向上找 clickable parent）。
     *
     * 从 [node] 向父节点逐层查找，返回第一个 [AccessibilityNodeInfo.isClickable] 为 true 的祖先。
     * 为防止回环或层级过深，最多向上查找 10 层。
     *
     * @param node 起始节点
     * @return 第一个可点击的祖先节点；不存在则返回 null
     */
    fun findClickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? { // 入口：向上查找可点击祖先
        var current = node // 当前节点指针
        var depth = 0 // 已向上查找层数
        while (current != null && depth < 10) { // 限制最多向上 10 层，防止节点树异常导致死循环
            if (current.isClickable) return current // 当前可点击则返回
            current = current.parent // 否则继续向上
            depth++ // 层数加一
        }
        return null // 超过限制仍未找到返回 null
    }

    /**
     * 获取节点中心坐标（屏幕绝对坐标）。
     *
     * 读取 [AccessibilityNodeInfo.getBoundsInScreen]，并过滤掉宽高为 0 的不可见节点。
     * 返回的 [android.graphics.Rect] 为节点在屏幕上的边界矩形，调用方需自行计算中心点。
     *
     * @param screenWidth 屏幕宽（像素）；<=0 表示调用方不需要屏幕校验
     * @param screenHeight 屏幕高（像素）；<=0 表示调用方不需要屏幕校验
     * @return 节点屏幕边界矩形；节点为 null、不可见或中心点越界返回 null
     */
    fun nodeCenter(
        node: AccessibilityNodeInfo?,
        screenWidth: Int = 0,
        screenHeight: Int = 0
    ): android.graphics.Rect? { // 入口：取节点屏幕边界矩形
        if (node == null) return null // 节点为 null 直接返回 null
        val rect = android.graphics.Rect() // 创建矩形对象
        node.getBoundsInScreen(rect) // 填入屏幕坐标边界
        if (rect.width() <= 0 || rect.height() <= 0) return null // 过滤掉尺寸为 0 的不可见节点
        if (screenWidth > 0 && screenHeight > 0) { // 调用方要求屏幕校验时，中心点必须落在屏幕内
            val cx = rect.exactCenterX() // 中心 X
            val cy = rect.exactCenterY() // 中心 Y
            if (cx < 0f || cy < 0f || cx >= screenWidth || cy >= screenHeight) return null // 越界节点交给上层记 W 后放弃
        }
        return rect // 返回可用边界
    }

    /**
     * 安全回收 [AccessibilityNodeInfo]。
     *
     * Android 11（API 30）起 recycle 已是 no-op；仅在更低版本执行实际回收，
     * 避免在 SDK 30+ 上调用已废弃 API。
     *
     * @param node 可为 null 的节点；为 null 时直接返回
     */
    fun safeRecycle(node: AccessibilityNodeInfo?) { // 入口：安全回收节点
        @Suppress("DEPRECATION") // 抑制 recycle 已废弃的警告
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) node?.recycle() // 仅在 Android 11 以下才真正调用 recycle
    }
}
