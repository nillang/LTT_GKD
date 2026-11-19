package com.ltt.gkd.service

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.ltt.gkd.App
import com.ltt.gkd.R
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 保活前台服务（§10.6 P0-2 / §5.63）。
 *
 * 三个启动入口：
 * 1. [BootReceiver]：开机或 APK 覆盖安装后，缩短无障碍被重置的空窗期；
 * 2. [SkipAccessibilityService.onUnbind]：掉绑瞬间接住进程，避免失去 FGS 后被清理；
 * 3. [com.ltt.gkd.ui.main.MainActivity]：常驻保活开启时拉起，作为常态进程锚点。
 *
 * 职责：
 * - **保住进程**：specialUse 前台服务，进程活着 = 通知监听 requestRebind 自救、
 *   看门狗快速复核都有执行基础；
 * - **即时检查**：启动即跑一次看门狗检查；
 * - **退场策略**：常驻开关（keepAliveAlways，默认开启）打开时双健康也不退场；
 *   用户显式关闭后恢复"双健康约 60 秒自动退场"，只在掉绑空窗期短暂存在。
 */
class KeepAliveService : Service() { // 前台保活服务类

    companion object { // 伴生对象：常量集中
        /** 前台通知固定 ID（1001 为无障碍服务占用，此处独立避免覆盖）。 */
        private const val NOTIFY_ID = 1002 // 保活通知 ID
        /** instance 轮询间隔（毫秒）：30 秒平衡实时性与耗电。 */
        private const val POLL_INTERVAL_MS = 30_000L // 轮询间隔（双健康时的常态周期）
        private const val RECOVER_POLL_INTERVAL_MS = 8_000L // 掉绑期间的恢复探测周期
    }

    /** §10.6 P2-2：可选悬浮窗通道的视图引用（仅用户已授权悬浮窗时挂载，销毁时移除）。 */
    private var overlayView: android.view.View? = null // 悬浮窗视图引用

    /** 服务协程作用域：SupervisorJob 保证轮询任务异常不互相波及。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default) // 服务作用域

    override fun onBind(intent: Intent?): IBinder? = null // 纯启动型服务，不支持绑定

    override fun onCreate() { // 服务创建回调
        super.onCreate() // 调用父类
        Logger.i("保活服务创建（常驻/开机/掉绑兜底）") // 记录创建
        // 前台化：必须先于 5 秒 ANR 窗口完成，否则系统会杀服务（ForegroundServiceDidNotStartInTimeException）
        runCatching { startForegroundCompat(buildForegroundNotification()) } // 前台化（带类型）
            .onFailure { Logger.w("保活服务前台化失败，继续以非前台模式运行", it) } // 失败记日志不中断
        // 即时看门狗检查：开机后 ColorOS 可能未恢复无障碍，立即发现立即提醒
        scope.launch { // 异步执行（checkOnce 是挂起函数）
            runCatching { ServiceWatchdog.checkOnce(this@KeepAliveService) } // 跑一次检查
                .onFailure { Logger.w("开机即时看门狗检查失败", it) } // 失败记日志
        }
        // 常驻模式：读取开关后把通知文案切换为"常驻保活"，并据此决定是否允许退场
        scope.launch {
            val alwaysOn = runCatching { App.get().settings.keepAliveAlways.first() }.getOrDefault(false)
            if (alwaysOn) {
                // 同 ID 重入前台：只刷新通知文案，不产生新通知
                runCatching { startForegroundCompat(buildForegroundNotification(hold = true)) }
                    .onFailure { Logger.d("常驻保活通知刷新失败", it) }
            }
            startInstancePolling(alwaysOn) // 轮询入口
        }
        // §10.6 P2-2：可选悬浮窗通道——默认关闭，仅用户在设置页显式开启后才挂载
        // （TYPE_APPLICATION_OVERLAY；未授权悬浮窗时 attach 内部静默跳过，不骚扰不报错）
        scope.launch {
            val enabled = runCatching { App.get().settings.keepAliveOverlayEnabled.first() }.getOrDefault(false)
            if (KeepAlivePolicy.overlayEnabled(enabled)) {
                overlayView = KeepAliveOverlay.attach( // 挂载悬浮窗
                    this@KeepAliveService, // 服务上下文
                    android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY // 应用覆盖层类型
                )
            }
        }
    }

    /**
     * 轮询无障碍服务 instance。
     *
     * 常驻模式（alwaysOn=true）永不退场；否则双健康连续两轮（约 60 秒）后自动退场。
     * 未连接时靠看门狗通知引导用户手动恢复。
     *
     * 退场仅依据 instance（运行时真实连接状态），不依赖设置开关——
     * 设置开着但绑定失败的场景本服务必须继续保活。
     */
    private fun startInstancePolling(alwaysOn: Boolean) { // 轮询逻辑
        scope.launch { // 轮询协程
            var confirmCount = 0 // 连续确认计数
            while (true) { // 无限轮询，靠退场条件或服务销毁终止
                // 动态间隔（2026-11-19）：无障碍正常时 30 秒足够；断开时缩短到 8 秒，
                // 让敏感场景（银行/扫码/设置）结束后能尽快发现并恢复，而不是干等一个长周期。
                // 只按无障碍状态判断：通知监听有自己的协调器与闹钟重绑，不需要本服务加速，
                // 否则用户关闭通知监听功能时会退化成长期 8 秒轮询。
                val a11yHealthyNow = SkipAccessibilityService.instance != null
                delay(if (a11yHealthyNow) POLL_INTERVAL_MS else RECOVER_POLL_INTERVAL_MS)
                val a11yOk = SkipAccessibilityService.instance != null // 无障碍连接状态
                val listenerGranted = androidx.core.app.NotificationManagerCompat
                    .getEnabledListenerPackages(this@KeepAliveService)
                    .contains(packageName) // 用户是否仍授权通知使用权
                val listenerConnected = com.ltt.gkd.notification.service.FoxNotificationListener.instance != null // 监听实例是否在连
                if (KeepAlivePolicy.bothHealthy(a11yOk, listenerGranted, listenerConnected)) { // 双健康才允许退场
                    confirmCount++ // 计数累加
                    if (KeepAlivePolicy.shouldExit(confirmCount)) { // 连续确认达标
                        if (alwaysOn) { // §5.59 P2：常驻模式不退场
                            confirmCount = 0 // 重置计数，下轮再判（开关是快照，运行期不变）
                            Logger.d("event=keepalive_hold reason=always_on") // 结构化保持事件
                        } else { // 默认模式：退场
                            Logger.i("event=keepalive_exit reason=both_healthy") // 结构化退场事件
                            stopSelf() // 停止自身（通知随 stopForeground 移除）
                            return@launch // 结束轮询协程
                        }
                    }
                } else { // 任一不健康，重置防抖计数
                    confirmCount = 0 // 清零
                    if (listenerGranted) { // 用户已授权但监听未连，触发一次健康检查/重绑
                        runCatching {
                            com.ltt.gkd.notification.health.ListenerHealthCoordinator
                                .check(this@KeepAliveService, "keepalive")
                        }.onFailure { Logger.w("保活轮询监听健康检查失败", it) }
                    }
                    if (!a11yOk) { // §5.59 P1-1：无障碍未连且特权通道可用时自动修复
                        // tryAutoFix 内部自带 2 分钟节流 + 3 秒复查，30 秒轮询不会刷设置表
                        runCatching {
                            ServiceWatchdog.tryAutoFix(this@KeepAliveService, System.currentTimeMillis())
                        }.onFailure { Logger.d("保活轮询自动修复失败，依赖看门狗告警兜底", it) }
                    }
                }
            }
        }
    }

    /** 构建前台常驻通知：低重要性静默；常驻模式与掉绑空窗期使用不同文案。 */
    private fun buildForegroundNotification(hold: Boolean = false): Notification = // 构建通知
        NotificationCompat.Builder(this, App.CHANNEL_SERVICE) // 复用跳过服务渠道（低重要性）
            .setContentTitle(
                getString(if (hold) R.string.keepalive_hold_title else R.string.keepalive_foreground_title)
            ) // 标题：常驻 / 恢复中
            .setContentText(
                getString(if (hold) R.string.keepalive_hold_text else R.string.keepalive_foreground_text)
            ) // 正文：常驻 / 等待恢复
            .setSmallIcon(android.R.drawable.ic_menu_compass) // 小图标（与无障碍服务一致）
            .setOngoing(true) // 常驻，不可滑动移除
            .setPriority(NotificationCompat.PRIORITY_LOW) // 低优先级静默
            .build() // 构建完成

    /** 带类型前台化（Android 14+ 必须显式声明 specialUse 类型）。 */
    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) { // Android 14+
            startForeground(NOTIFY_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else { // 低版本
            startForeground(NOTIFY_ID, notification)
        }
    }

    override fun onDestroy() { // 服务销毁回调
        KeepAliveOverlay.remove(this, overlayView) // §10.6 P2-2：移除悬浮窗（避免窗口泄漏）
        overlayView = null // 清空引用
        scope.cancel() // 取消协程作用域（轮询随之停止）
        Logger.i("保活服务销毁") // 记录销毁
        super.onDestroy() // 调用父类
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int { // 启动命令回调
        super.onStartCommand(intent, flags, startId) // 调用父类
        return START_STICKY // 被杀后系统尝试重建（保活语义）
    }
}
