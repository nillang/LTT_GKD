package com.ltt.gkd.service

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ltt.gkd.App
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 看门狗通知"一键恢复"action 的广播接收器（§10.6 P1-2）。
 *
 * 用户点击看门狗告警通知上的"一键恢复"按钮 → 本接收器执行 [A11yFixer.fixA11yService]。
 * 前提：用户已通过 adb 授予 WRITE_SECURE_SETTINGS（未授权时通知不显示该按钮）。
 *
 * 流程：收到广播 → 全局作用域异步执行修复 → 等 3 秒复查 → 恢复成功则清除告警通知。
 */
class FixA11yReceiver : BroadcastReceiver() { // 一键修复广播接收器类

    override fun onReceive(context: Context, intent: Intent) { // 收到广播回调
        Logger.i("收到一键恢复请求，执行 fixA11y") // 记录用户动作
        // 广播 onReceive 必须快速返回，修复（含 500ms 重绑延时 + 写设置 binder 调用）放全局作用域异步执行
        App.get().appScope.launch { // 全局协程（SupervisorJob 兜底，异常不外溢）
            val ok = A11yFixer.fixA11yService(context) // 执行程序化恢复
            if (ok) { // 指令已执行
                delay(3_000L) // 等 3 秒让系统完成异步重绑
                if (SkipAccessibilityService.instance != null) { // 复查已恢复
                    Logger.i("一键恢复成功，清除告警通知") // 记录成功
                    val nm = context.getSystemService(NotificationManager::class.java) // 取通知管理器
                    runCatching { nm?.cancel(ServiceWatchdog.NOTIFY_ID) } // 清除看门狗告警通知（引用同对象常量防漂移）
                } else { // 复查仍未恢复
                    Logger.w("一键恢复指令已执行但服务未恢复，保留告警通知等待下个看门狗周期") // 记录异常
                }
            } else { // 指令失败（未授权/写异常）
                Logger.w("一键恢复执行失败（可能未授权），通知保留") // 记录失败
            }
        }
    }
}
