package com.ltt.gkd.service

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.ltt.gkd.util.Logger

/**
 * 1px 悬浮窗保活工具（§10.6 P2-2，参照 GKD KeepAliveOverlayCoordinator 设计）。
 *
 * 原理：进程持有"窗口"时，系统（含 ColorOS）的进程回收优先级会显著降低——
 * 挂一个 1px 全透明 View 让进程始终持有窗口句柄，是 GKD 验证过的保活手段。
 *
 * 双通道互补（GKD 同款）：
 * 1. **无障碍侧 [TYPE_ACCESSIBILITY_OVERLAY]**：无需任何权限，仅在无障碍服务上下文
 *    可添加，随服务连接/解绑挂载/移除——服务正常运行的常态主力；
 * 2. **前台服务侧 [TYPE_APPLICATION_OVERLAY]**：需要用户授权"显示悬浮窗"
 *    （[Settings.canDrawOverlays]），未授权时自动跳过不报错——掉绑空窗期
 *    （KeepAliveService 存续期间）的补充，仅在用户已授权时生效。
 *
 * 视觉零影响：1px × 1px 全透明，不可聚焦、不可触摸，位置固定在屏幕左上角外。
 */
object KeepAliveOverlay { // 悬浮窗保活工具对象

    /** 各调用方持有自己的 View 引用，本对象只提供挂载/移除原语。 */

    /**
     * 挂载 1px 透明悬浮窗。
     *
     * @param context 服务上下文（决定窗口类型可用性）
     * @param windowType 窗口类型（ACCESSIBILITY_OVERLAY / APPLICATION_OVERLAY）
     * @return 挂载成功的 View（移除时传回 [remove]），失败返回 null（调用方忽略即可）
     */
    fun attach(context: Context, windowType: Int): View? { // 挂载悬浮窗
        return runCatching { // 护栏：窗口 API 在不同 ROM 上行为差异大
            // APPLICATION_OVERLAY 前置检查：未授权直接跳过（不抛异常不骚扰）
            if (windowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY && // 应用悬浮窗类型
                !Settings.canDrawOverlays(context)) { // 未授权悬浮窗
                Logger.d("悬浮窗保活：未授权悬浮窗权限，跳过 APPLICATION_OVERLAY 通道") // 记录跳过
                return null // 静默跳过
            }
            val wm = context.getSystemService(WindowManager::class.java) ?: return null // 取窗口管理器
            val view = View(context) // 1px 占位视图
            val params = WindowManager.LayoutParams( // 窗口参数
                1, 1, // 1px × 1px 最小尺寸
                windowType, // 窗口类型（调用方指定）
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or // 不可触摸（不拦截任何手势）
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or // 不可聚焦（不抢输入）
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or // 允许定位到屏幕边界外
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, // 硬件加速（避免软渲染耗电）
                PixelFormat.TRANSPARENT // 全透明
            ).apply { // 参数初始化块
                gravity = Gravity.TOP or Gravity.START // 定位基准：左上角
                x = 0 // x 坐标（配合 NO_LIMITS 可移出屏幕，此处留在角落最小影响）
                y = 0 // y 坐标
            }
            wm.addView(view, params) // 挂载窗口
            Logger.d("悬浮窗保活：已挂载 1px 窗口（type=$windowType）") // 记录挂载
            view // 返回视图引用
        }.onFailure { // 挂载失败
            Logger.d("悬浮窗保活挂载失败（不影响功能，仅失去该通道保活）", it) // 失败记 debug（预期内的 ROM 差异）
        }.getOrNull() // 失败返回 null
    }

    /**
     * 移除悬浮窗（服务解绑/销毁时调用，避免窗口泄漏）。
     *
     * @param context 服务上下文（取 WindowManager）
     * @param view [attach] 返回的 View 引用，null 时无操作
     */
    fun remove(context: Context, view: View?) { // 移除悬浮窗
        if (view == null) return // 无视图无操作
        runCatching { // 护栏：窗口已失效（服务销毁）时移除可能抛异常
            context.getSystemService(WindowManager::class.java)?.removeView(view) // 移除窗口
            Logger.d("悬浮窗保活：已移除 1px 窗口") // 记录移除
        }.onFailure { Logger.d("悬浮窗保活移除失败（窗口可能已随服务销毁）", it) } // 失败记 debug
    }
}
