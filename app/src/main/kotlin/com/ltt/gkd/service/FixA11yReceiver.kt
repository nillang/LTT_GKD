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
            val ok = A11yRecovery.recover(context, A11yRecovery.Trigger.USER) // 统一协调者：不节流，等待真实重绑
            if (ok) { // 已恢复
                Logger.i("一键恢复成功，清除告警通知") // 记录成功
                val nm = context.getSystemService(NotificationManager::class.java) // 取通知管理器
                runCatching { nm?.cancel(ServiceWatchdog.NOTIFY_ID) } // 清除看门狗告警通知（引用同对象常量防漂移）
            } else { // 未恢复（未授权/写异常/敏感场景门控）
                Logger.w("一键恢复未生效（可能未授权或仍在敏感界面），通知保留") // 记录失败
            }
        }
    }
}
