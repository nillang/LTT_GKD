package com.ltt.gkd.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.ltt.gkd.util.Logger

/**
 * 开机/覆盖安装广播接收器（§10.6 P0-2 / §5.63）。
 *
 * 背景（2026-10-15 实证）：手机重启后 ColorOS 不会自动恢复无障碍服务绑定
 * （10-15 06:38 重启 → 07:23 看门狗才发现掉绑 → 07:50 用户手动恢复，空窗 1 小时+）。
 * 此外 APK 覆盖安装（MY_PACKAGE_REPLACED）也可能重置无障碍绑定，同样需要立即兜底。
 *
 * 两个 action 都是 Android 12+ 启动前台服务的豁免场景，收到后拉起 [KeepAliveService]：
 * 1. 保住进程——进程活着是通知监听 requestRebind 自救（§10.6 P0-1）和
 *    看门狗快速复核能执行的前提；
 * 2. 服务内立即跑一次看门狗检查（掉绑从"最长 1 小时才发现"缩短到开机后几分钟内）；
 * 3. 同时续排监听健康闹钟与看门狗闹钟，覆盖 WorkManager 被延迟的场景。
 *
 * 注：无障碍开关本身无法被普通 App 程序化恢复（需系统级权限），
 * BootReceiver 的职责是"尽快发现 + 保住进程"。
 */
class BootReceiver : BroadcastReceiver() { // 开机广播接收器类

    override fun onReceive(context: Context, intent: Intent) { // 收到广播回调
        val action = intent.action // 当前广播动作
        // MY_PACKAGE_REPLACED：APK 覆盖安装后系统可能重置无障碍绑定，同样需要拉起保活与自愈（§5.64）
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return // 只处理启动类广播
        Logger.i("收到 $action，拉起保活服务") // 记录自启动动作
        // 转发给前台服务处理（goAsync 场景下 onReceive 需快速返回，重活交给服务）
        val svc = Intent(context, KeepAliveService::class.java) // 构造保活服务意图
        runCatching { // 启护栏：Android 12+ 从 BOOT_COMPLETED/MY_PACKAGE_REPLACED 广播启动前台服务是豁免场景
            if (Build.VERSION.SDK_INT >= 26) { // Android 8+ 必须用 startForegroundService
                context.startForegroundService(svc) // 启动前台服务（服务内 5 秒内必须 startForeground）
            } else { // 低版本直接启动
                context.startService(svc) // 普通启动
            }
        }.onFailure { Logger.w("开机拉起保活服务失败", it) } // 失败记日志（不影响系统广播流程）
        // 无论保活服务是否成功，都排一次监听健康检查：覆盖“服务启动失败但监听可自救”的场景
        com.ltt.gkd.notification.health.ListenerHealthScheduler.schedulePeriodic(context)
        // §5.64：排一次看门狗闹钟——WorkManager 在国产 ROM 上常被延迟数小时，
        // 系统级闹钟是进程被普通回收后仍能重新拉起执行自愈的通道
        WatchdogAlarm.schedule(context)
    }
}
