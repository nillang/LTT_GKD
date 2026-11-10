package com.ltt.gkd.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.ltt.gkd.util.Logger

/**
 * 开机广播接收器（§10.6 P0-2，参照 GKD BootReceiver 设计）。
 *
 * 背景（2026-10-15 实证）：手机重启后 ColorOS 不会自动恢复无障碍服务绑定
 * （10-15 06:38 重启 → 07:23 看门狗才发现掉绑 → 07:50 用户手动恢复，空窗 1 小时+）。
 * 此前小狐完全被动：开机后无任何组件运行，只能等 15 分钟周期看门狗或用户主动打开 App。
 *
 * BOOT_COMPLETED 是 Android 12+ 启动前台服务的豁免场景之一（官方文档明确），
 * 收到广播后拉起 [KeepAliveService]（specialUse 前台服务）：
 * 1. 保住进程——进程活着是通知监听 requestRebind 自救（§10.6 P0-1）和
 *    看门狗快速复核能执行的前提；
 * 2. 服务内立即跑一次看门狗检查（掉绑从"最长 1 小时才发现"缩短到开机后几分钟内）；
 * 3. 服务内轮询无障碍 instance，ColorOS 若延迟自动恢复（多数情况会恢复），
 *    恢复后 KeepAliveService 自动退场，不留多余常驻通知。
 *
 * 注：无障碍开关本身无法被普通 App 程序化恢复（需系统级权限），
 * BootReceiver 的职责是"尽快发现 + 保住进程"。
 */
class BootReceiver : BroadcastReceiver() { // 开机广播接收器类

    override fun onReceive(context: Context, intent: Intent) { // 收到广播回调
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return // 只处理开机完成广播
        Logger.i("收到开机广播，拉起保活服务") // 记录开机自启动作
        // 转发给前台服务处理（goAsync 场景下 onReceive 需快速返回，重活交给服务）
        val svc = Intent(context, KeepAliveService::class.java) // 构造保活服务意图
        runCatching { // 启护栏：Android 12+ 从 BOOT_COMPLETED 广播启动前台服务是豁免场景
            if (Build.VERSION.SDK_INT >= 26) { // Android 8+ 必须用 startForegroundService
                context.startForegroundService(svc) // 启动前台服务（服务内 5 秒内必须 startForeground）
            } else { // 低版本直接启动
                context.startService(svc) // 普通启动
            }
        }.onFailure { Logger.w("开机拉起保活服务失败", it) } // 失败记日志（不影响系统广播流程）
        // 无论保活服务是否成功，都排一次监听健康检查：覆盖“服务启动失败但监听可自救”的场景
        com.ltt.gkd.notification.health.ListenerHealthScheduler.schedulePeriodic(context)
    }
}
