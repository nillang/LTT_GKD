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
 * 开机保活服务（§10.6 P0-2，由 [BootReceiver] 拉起，参照 GKD StatusService 定位）。
 *
 * 职责（手机重启后 ColorOS 未恢复无障碍绑定的空窗期兜底）：
 * 1. **保住进程**：specialUse 前台服务，进程活着 = 通知监听 requestRebind 自救、
 *    看门狗快速复核、后续自动修复（§10.6 P1-1）都有执行基础；
 * 2. **即时检查**：启动即跑一次看门狗检查，掉绑告警从"等 15 分钟周期"提前到开机后即刻；
 * 3. **自动退场**：轮询 [SkipAccessibilityService.instance]，ColorOS 延迟自动恢复
 *    （多数重启场景会恢复）或用户手动恢复后，本服务自动 stopSelf——
 *    常态下不增加任何常驻通知，只在"服务掉绑空窗期"短暂存在。
 *
 * 退场防抖：连续 2 个轮询周期（共约 60 秒）确认 instance 非空才退场，
 * 避开绑定抖动导致的误退场（退了再拉需要再等开机广播，代价高）。
 */
class KeepAliveService : Service() { // 前台保活服务类

    companion object { // 伴生对象：常量集中
        /** 前台通知固定 ID（1001 为无障碍服务占用，此处独立避免覆盖）。 */
        private const val NOTIFY_ID = 1002 // 保活通知 ID
        /** instance 轮询间隔（毫秒）：30 秒平衡实时性与耗电。 */
        private const val POLL_INTERVAL_MS = 30_000L // 轮询间隔
        /** fixA11y 自动恢复最小重试间隔（毫秒）：防止每 30 秒轮询都写系统设置（§10.6 P1-1）。 */
        private const val FIX_RETRY_INTERVAL_MS = 120_000L // 2 分钟节流
    }

    /** 上次尝试 fixA11y 的时间戳（毫秒），跨轮询节流。 */
    @Volatile private var lastFixAt = 0L // 上次自恢复尝试时间

    /** §10.6 P2-2：可选悬浮窗通道的视图引用（仅用户已授权悬浮窗时挂载，销毁时移除）。 */
    private var overlayView: android.view.View? = null // 悬浮窗视图引用

    /** 服务协程作用域：SupervisorJob 保证轮询任务异常不互相波及。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default) // 服务作用域

    override fun onBind(intent: Intent?): IBinder? = null // 纯启动型服务，不支持绑定

    override fun onCreate() { // 服务创建回调
        super.onCreate() // 调用父类
        Logger.i("保活服务创建（开机/掉绑空窗期兜底）") // 记录创建
        // 前台化：必须先于 5 秒 ANR 窗口完成，否则系统会杀服务（ForegroundServiceDidNotStartInTimeException）
        runCatching { // 启护栏
            val notification = buildForegroundNotification() // 构建前台通知
            if (Build.VERSION.SDK_INT >= 34) { // Android 14+ 必须带类型启动
                startForeground(NOTIFY_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) // 带类型前台化
            } else { // 低版本
                startForeground(NOTIFY_ID, notification) // 普通前台化
            }
        }.onFailure { Logger.w("保活服务前台化失败，继续以非前台模式运行", it) } // 失败记日志不中断
        // 即时看门狗检查：开机后 ColorOS 可能未恢复无障碍，立即发现立即提醒
        scope.launch { // 异步执行（checkOnce 是挂起函数）
            runCatching { ServiceWatchdog.checkOnce(this@KeepAliveService) } // 跑一次检查
                .onFailure { Logger.w("开机即时看门狗检查失败", it) } // 失败记日志
        }
        // 启动 instance 轮询：无障碍恢复后自动退场
        startInstancePolling() // 轮询入口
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
     * 轮询无障碍服务 instance，连续确认非空后自动退场。
     *
     * §10.6 P1-1：未连接且已授权 WRITE_SECURE_SETTINGS 时，周期性执行 fixA11y 自动恢复
     * （2 分钟节流，防止每 30 秒都写系统设置）；未授权用户靠看门狗通知引导手动恢复。
     *
     * 退场仅依据 instance（运行时真实连接状态），不依赖设置开关——
     * 设置开着但绑定失败的场景本服务必须继续保活。
     */
    private fun startInstancePolling() { // 轮询逻辑
        scope.launch { // 轮询协程
            var confirmCount = 0 // 连续确认计数
            while (true) { // 无限轮询，靠退场条件或服务销毁终止
                delay(POLL_INTERVAL_MS) // 等待一个周期
                val a11yOk = SkipAccessibilityService.instance != null // 无障碍连接状态
                val listenerGranted = androidx.core.app.NotificationManagerCompat
                    .getEnabledListenerPackages(this@KeepAliveService)
                    .contains(packageName) // 用户是否仍授权通知使用权
                val listenerConnected = com.ltt.gkd.notification.service.FoxNotificationListener.instance != null // 监听实例是否在连
                if (KeepAlivePolicy.bothHealthy(a11yOk, listenerGranted, listenerConnected)) { // 双健康才允许退场
                    confirmCount++ // 计数累加
                    if (KeepAlivePolicy.shouldExit(confirmCount)) { // 连续确认达标
                        Logger.i("event=keepalive_exit reason=both_healthy") // 结构化退场事件
                        stopSelf() // 停止自身（通知随 stopForeground 移除）
                        return@launch // 结束轮询协程
                    }
                } else { // 任一不健康，重置防抖计数
                    confirmCount = 0 // 清零
                    if (listenerGranted) { // 用户已授权但监听未连，触发一次健康检查/重绑
                        runCatching {
                            com.ltt.gkd.notification.health.ListenerHealthCoordinator
                                .check(this@KeepAliveService, "keepalive")
                        }.onFailure { Logger.w("保活轮询监听健康检查失败", it) }
                    }
                    // §10.6 P1-1 + P2-3：特权通道可用（直写授权或 Shizuku）时周期性自动恢复
                    val now = System.currentTimeMillis() // 当前时间
                    val privileged = A11yFixer.hasSecureSettingsPermission(this@KeepAliveService) || // 直写已授权
                            A11yFixer.isShizukuAvailable() // 或 Shizuku 可用
                    if (KeepAlivePolicy.shouldAttemptA11yFix(
                            a11yOk, privileged, now, lastFixAt, FIX_RETRY_INTERVAL_MS
                        )
                    ) { // 允许自修复
                        lastFixAt = now // 更新尝试时间
                        Logger.i("保活轮询：无障碍未连接且已授权，尝试 fixA11y 自动恢复") // 记录自恢复动作
                        runCatching { A11yFixer.fixA11yService(this@KeepAliveService) } // 执行修复（含护栏）
                            .onFailure { Logger.w("保活轮询 fixA11y 失败", it) } // 失败记日志
                    }
                }
            }
        }
    }

    /** 构建前台常驻通知：低重要性静默，说明当前处于保活兜底状态。 */
    private fun buildForegroundNotification(): Notification = // 构建通知
        NotificationCompat.Builder(this, App.CHANNEL_SERVICE) // 复用跳过服务渠道（低重要性）
            .setContentTitle(getString(R.string.keepalive_foreground_title)) // 标题
            .setContentText(getString(R.string.keepalive_foreground_text)) // 正文
            .setSmallIcon(android.R.drawable.ic_menu_compass) // 小图标（与无障碍服务一致）
            .setOngoing(true) // 常驻，不可滑动移除
            .setPriority(NotificationCompat.PRIORITY_LOW) // 低优先级静默
            .build() // 构建完成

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
