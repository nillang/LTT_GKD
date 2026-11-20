package com.ltt.gkd.gesture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.ltt.gkd.util.Logger
import com.ltt.gkd.util.NodeUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 手势模拟器：执行节点点击 / 坐标点击。
 *
 * minSdk = 26（Android 8.0），dispatchGesture 自 API 24 起可用，无需版本判断。
 * 对于无法通过 [AccessibilityNodeInfo.performAction] 触发的节点，
 * 改用坐标手势更接近真人点击，规避部分 App 的"必须真实点击"检测。
 *
 * @param service 无障碍服务，提供 dispatchGesture 能力
 */
class GestureSimulator(private val service: AccessibilityService) { // 构造：保存服务实例

    companion object {
        /**
         * 手势结果回调超时（毫秒）。
         *
         * 审查 P0-#4：OEM 丢失 GestureResultCallback 时协程永挂 → WindowEventProcessor 的
         * attemptInFlight 永不释放 → 整个跳过功能永久停摆且无日志。手势本身最长几十毫秒，
         * 1.5 秒足够宽裕；超时按失败返回，让上层释放闸门并继续处理后续事件。
         */
        private const val GESTURE_TIMEOUT_MS = 1_500L // 手势回调超时
    }

    /**
     * 点击节点中心坐标，使用 dispatchGesture。
     *
     * @param rect 节点边界矩形
     * @param holdMs 按下持续时间，默认 40ms 模拟快速点击
     * @return 手势是否分发并完成
     */
    suspend fun tapAt(rect: Rect, holdMs: Long = 40L): Boolean { // 入口：按矩形点击
        return tapAt(rect.exactCenterX(), rect.exactCenterY(), holdMs) // 转为坐标点击
    }

    /**
     * 点击屏幕坐标。
     *
     * 通过 [GestureDescription] + [AccessibilityService.dispatchGesture] 在指定坐标模拟一次按下-抬起。
     *
     * @param x 屏幕 X 坐标
     * @param y 屏幕 Y 坐标
     * @param holdMs 按下持续时间，默认 40ms
     * @return 手势是否分发并完成
     */
    suspend fun tapAt(x: Float, y: Float, holdMs: Long = 40L): Boolean { // 入口：按坐标点击
        val dm = service.resources.displayMetrics // 当前屏幕尺寸（旋转/分屏后以服务侧为准）
        if (!GestureBounds.isInside(x, y, dm.widthPixels, dm.heightPixels)) { // 负值/NaN/越界会触发 Path bounds 异常
            Logger.w("忽略越界点击坐标 ($x, $y)，屏幕 ${dm.widthPixels}x${dm.heightPixels}") // 记录原始坐标便于溯源规则/OCR
            return false // 本次跳过失败，但不崩溃
        }
        val path = Path().apply { moveTo(x, y) } // 在 (x,y) 创建路径起点
        val stroke = GestureDescription.StrokeDescription(path, 0L, holdMs) // 描边：起点 0、持续 holdMs
        val gesture = GestureDescription.Builder().addStroke(stroke).build() // 构造手势
        val ok = dispatchAndWait(gesture) // 分发并等待结果
        // 给系统时间分发点击事件
        delay(60) // 等待 60ms
        return ok // 返回是否成功
    }

    /**
     * 在节点或其可点击祖先上执行 performAction(ACTION_CLICK)。
     *
     * 若 [node] 本身不可点击，则向上查找最近的可点击祖先执行点击。
     *
     * @param node 目标节点
     * @return 点击动作是否成功分发（不代表目标 App 真正响应）
     */
    fun clickNode(node: AccessibilityNodeInfo?): Boolean { // 入口：语义点击
        if (node == null) return false // 节点为空直接失败
        val target = NodeUtils.findClickableAncestor(node) ?: node // 找可点击祖先，无则用节点本身
        return target.performAction(AccessibilityNodeInfo.ACTION_CLICK) // 执行 ACTION_CLICK
    }

    /**
     * 节点点击兜底：先 performAction，失败则回退坐标手势。
     *
     * 优先用语义点击（[clickNode]），失败时再用坐标手势 [tapAt]，提高点击成功率。
     *
     * @param node 目标节点
     * @return 任一方式成功即返回 true；都失败返回 false
     */
    suspend fun clickNodeOrCoord(node: AccessibilityNodeInfo?): Boolean { // 入口：节点点击兜底
        if (node == null) return false // 节点为空直接失败
        val dm = service.resources.displayMetrics // 屏幕尺寸（容器判定与坐标兜底都要用，提前取一次）
        // 安全护栏：命中的文字节点若位于一个"占据大面积屏幕"的可点击容器(整张卡片/banner/列表项)内，
        // 冒泡点击会触发导航(如京东跳"国家补贴"、淘宝跳"退款/售后")。此类过大目标不作语义点击。
        val target = NodeUtils.findClickableAncestor(node) ?: node // 找可点击祖先，无则用节点本身
        if (isTooLargeToClick(target, dm)) { // 目标过大 = 容器而非按钮
            // §5.61：整屏可点的开屏广告里，"跳过"文字节点的可点击祖先恰好就是那个全屏广告容器
            // （点它 = 跳转商品详情）。旧实现在这里直接 return false 且不做坐标回退，
            // 导致这类广告 100% 漏跳。现在区分两种情况：
            //   - 命中节点自身也是大块 → 确实是容器，拒绝（防误触导航）；
            //   - 命中节点自身是小按钮（跳过/关闭胶囊）→ 点它自己的中心坐标，
            //     既不触发容器导航，也不放弃这次跳过机会。
            if (isTooLargeToClick(node, dm)) { // 命中节点本身即大块
                Logger.w("拒绝点击过大容器（命中节点自身即大块），避免误触导航") // 记录 warn
                return false // 直接失败
            }
            val own = NodeUtils.nodeCenter(node, dm.widthPixels, dm.heightPixels) ?: run { // 取命中节点自身中心
                Logger.w("过大容器内的命中节点无可点击坐标") // 打 warn 日志
                return false // 返回失败
            }
            Logger.d("过大容器内的命中节点，改点节点自身中心") // 记录降级路径
            return tapAt(own) // 点按钮本体，而非全屏容器
        }
        if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { // 语义点击
            Logger.d("performAction(ACTION_CLICK) 成功") // 记录成功
            return true // 返回成功
        }
        val rect = NodeUtils.nodeCenter(node, dm.widthPixels, dm.heightPixels) ?: run { // 取命中节点自身边界
            Logger.w("节点无可点击坐标（不可见或中心越界）") // 打 warn 日志
            return false // 返回失败
        }
        Logger.d("performAction 失败，回退坐标手势") // 记录回退
        return tapAt(rect) // 点击命中节点自身中心（通常即按钮位置）
    }

    /**
     * 判断可点击目标是否"过大"——占据屏幕过大比例者视为卡片/容器而非广告按钮。
     *
     * 广告"跳过/关闭"按钮通常很小；而整张商品卡片、banner、列表项往往接近全屏宽且有相当高度，
     * 冒泡点击它们会触发页面跳转（误点）。
     *
     * 比例判定委托 [GestureBounds.tooLarge]（纯函数，便于 JVM 单测）。
     *
     * @param node 待判定的目标节点
     * @param dm 当前屏幕尺寸
     * @return 宽占比 ≥0.85 且 高占比 ≥0.35 时返回 true（过大）
     */
    private fun isTooLargeToClick(node: AccessibilityNodeInfo?, dm: android.util.DisplayMetrics): Boolean { // 内部：判定目标是否过大
        if (node == null) return false // 空节点不拦截（交由上游处理）
        val r = Rect() // 复用矩形取屏幕坐标边界
        runCatching { node.getBoundsInScreen(r) }.getOrElse { return false } // 取边界失败则不拦截
        return GestureBounds.tooLarge(r.width(), r.height(), dm.widthPixels, dm.heightPixels) // 委托纯函数判定
    }

    /**
     * 分发手势并挂起等待结果回调。
     *
     * 将 [AccessibilityService.dispatchGesture] 的异步回调包装为挂起函数，
     * 通过 [suspendCancellableCoroutine] 恢复协程；手势完成/取消/被拒绝分别返回对应布尔值。
     *
     * @param gesture 已构造好的手势描述
     * @return true 表示手势已完成；false 表示被取消或被拒绝
     */
    private suspend fun dispatchAndWait(gesture: GestureDescription): Boolean { // 内部：分发手势并等待
        val result = withTimeoutOrNull(GESTURE_TIMEOUT_MS) { // 超时兜底：回调丢失也不能让协程永挂
            suspendCancellableCoroutine { cont -> // 把回调转挂起
                val dispatched = service.dispatchGesture( // 调用 dispatchGesture
                    gesture, // 手势描述
                    object : AccessibilityService.GestureResultCallback() { // 结果回调
                        override fun onCompleted(g: GestureDescription?) { // 完成
                            Logger.d("gesture completed") // 记录完成
                            if (cont.isActive) cont.resume(true) // 协程仍活跃则恢复返回 true
                        }

                        override fun onCancelled(g: GestureDescription?) { // 取消
                            Logger.w("gesture cancelled") // 记录取消
                            if (cont.isActive) cont.resume(false) // 协程仍活跃则恢复返回 false
                        }
                    },
                    null // handler，null 表示在主线程回调
                )
                if (!dispatched && cont.isActive) { // 系统拒绝分发且协程仍活跃
                    // 分发被系统拒绝（如服务未连接），直接返回 false
                    Logger.w("dispatchGesture 被拒绝") // 打 warn 日志
                    cont.resume(false) // 恢复返回 false
                }
            }
        }
        if (result == null) { // 超时：回调始终没来
            Logger.w("手势结果回调超时（${GESTURE_TIMEOUT_MS}ms），按失败处理并释放并发闸门") // 关键可观测点
            return false // 让上层 finally 释放 attemptInFlight
        }
        return result // 正常结果
    }
}
