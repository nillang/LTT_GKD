package com.ltt.gkd.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.ltt.gkd.notification.health.ListenerHealthCoordinator
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ltt.gkd.App
import com.ltt.gkd.R
import com.ltt.gkd.util.Logger
// SkipAccessibilityService 与本文件同包（com.ltt.gkd.service），无需 import
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit


/**
 * 无障碍服务看门狗。
 *
 * 背景：真机实测（OnePlus/ColorOS）发现服务崩溃或进程被系统回收后，系统可能不再自动重绑
 * （dumpsys accessibility 显示 Crashed services 常驻，甚至直接从启用列表移除），
 * 此后广告跳过完全失效且用户无感知——这正是"广告没跳过"的头号原因。
 * 应用侧无法强制重绑无障碍服务（需要系统级 WRITE_SECURE_SETTINGS），故看门狗的职责是：
 * **尽早发现"掉绑"并通过高优先级通知引导用户一键回到无障碍设置页重新开启**。
 *
 * 两个触发入口：
 * 1. [App] 启动时立即检查一次（用户打开小狐即可发现服务未运行，实时性最好）；
 * 2. [ensureScheduled] 排程的 15 分钟周期 Worker 兜底（覆盖进程长期驻留、服务中途掉绑的场景）。
 *
 * 判定"服务掉绑"（两个条件同时满足，且 3 秒后复确认仍满足才通知，避免绑定滞后的误报）：
 * 1. [SkipAccessibilityService.instance] 为 null（服务未连接）；
 * 2. AccessibilityManager 运行时已启用服务列表中不含本服务（真正没绑上）。
 *
 * 注意：不做"系统设置中是否启用"的前置过滤——真机实测（OnePlus/ColorOS）服务主线程崩溃后，
 * 系统会直接把服务从 ENABLED_ACCESSIBILITY_SERVICES 移除（用户没有任何感知），
 * 若按设置状态过滤会让这种最危险的掉绑静默漏报。主动关闭的用户点击通知到设置页，
 * 看到开关是关的，不会造成误解；骚扰代价远小于"跳过静默失效"的代价。
 */
object ServiceWatchdog { // 看门狗对象：检查逻辑 + 排程入口

    /** 唯一周期任务名。 */
    const val WORK_NAME = "service_watchdog" // 唯一任务名常量
    /** 掉绑后快速复核任务名（§5.40 E1）。 */
    const val QUICK_CHECK_NAME = "service_watchdog_quick" // 唯一快速复核任务名
    /** 恢复引导通知的固定 ID。 */
    const val NOTIFY_ID = 2001 // 固定通知 ID 常量（公开供 FixA11yReceiver 修复成功后清除）
    /** 恢复通知最小重复间隔（毫秒，§5.40 E1）：亮屏也会触发检查，防频繁解锁重复打扰；周期 Worker 15 分钟不受影响。 */
    private const val NOTIFY_MIN_INTERVAL_MS = 5 * 60 * 1000L // 5 分钟内只提醒一次
    /** 上次发送无障碍恢复通知的时间戳（毫秒）；与监听告警冷却分离，互不压制。 */
    @Volatile private var lastA11yNotifyAt = 0L // 上次无障碍提醒时间（进程内去重）

    /**
     * 确保周期看门狗已排程（应用启动时调用）。
     * 周期取 WorkManager 下限 15 分钟；不加约束以保证弱电场景仍能检查。
     * KEEP 策略：重复调用不覆盖已有排程。
     */
    fun ensureScheduled(context: Context) { // 排程方法
        runCatching { // 全程兜底：WorkManager 未初始化（Robolectric 测试）、进程被杀后重建等场景均静默跳过
            val request = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(15, TimeUnit.MINUTES) // 15 分钟周期
                .build() // 构建请求
            WorkManager.getInstance(context).enqueueUniquePeriodicWork( // 排程唯一周期任务
                WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request // KEEP：已排程则不重排
            )
        }.onFailure { Logger.w("看门狗排程失败（可能 WorkManager 未初始化）", it) } // 失败记日志但不抛
    }

    /**
     * 排程掉绑后的快速复核（§5.40 E1）。
     *
     * 实测 ColorOS 在无障碍服务掉绑后几十秒内杀死缓存进程，进程级动态广播接收器
     * （亮屏触发器）随之失效——SCREEN_ON 派发记录中已无本应用接收器。WorkManager
     * 持久化任务可在进程死亡后重新拉起进程执行，是国产 ROM 上唯一可靠的延迟触发通道：
     * 掉绑后约 30 秒复核一次，仍未恢复则立即提醒（不必等 15 分钟周期）。
     *
     * @param context 上下文
     * @param delayMs 延迟毫秒数（默认 30 秒，躲开掉绑瞬间的系统抖动与自动重绑窗口）
     */
    fun scheduleQuickCheck(context: Context, delayMs: Long = 30_000L) { // 排程快速复核
        runCatching { // 兜底：WorkManager 未初始化等场景静默跳过
            val request = OneTimeWorkRequestBuilder<ServiceWatchdogWorker>() // 一次性任务
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS) // 延迟执行
                .build() // 构建请求
            WorkManager.getInstance(context).enqueueUniqueWork( // 排程唯一一次性任务
                QUICK_CHECK_NAME, ExistingWorkPolicy.REPLACE, request // REPLACE：重复掉绑覆盖旧任务
            )
        }.onFailure { Logger.w("看门狗快速复核排程失败（可能 WorkManager 未初始化）", it) } // 失败记日志
    }

    /** 取消待执行的快速复核（服务重新连上时调用，避免无谓唤醒进程）。 */
    fun cancelQuickCheck(context: Context) { // 取消快速复核
        runCatching { WorkManager.getInstance(context).cancelUniqueWork(QUICK_CHECK_NAME) } // 取消唯一任务
            .onFailure { Logger.d("看门狗快速复核取消失败", it) } // 失败记 debug
    }

    /**
     * 执行一次掉绑检查，确认掉绑则发送恢复引导通知。
     * 覆盖两个服务（§10.4 任务⑦ 扩展）：
     * 1. 无障碍服务（原有逻辑）：instance 在连即正常；
     * 2. 通知监听服务（新增）：仅当用户已开启通知管理总开关且系统授权列表含本包，
     *    而监听 instance 为 null 时才视为掉绑（未开启/未授权不打扰）。
     * 全程兜底不抛异常，看门狗自身绝不干扰业务。
     */
    suspend fun checkOnce(ctx: Context) { // 检查入口（挂起，含宽限等待）
        runCatching { // 全程兜底
            if (SkipAccessibilityService.instance != null) { // 服务在连
                Logger.d("看门狗检查：服务在连，无需提醒") // §5.40 C2 静默路径可观测
            } else { // 无障碍服务不在连，走完整检查链
                if (isServiceBoundRuntime(ctx)) { // 运行时列表仍含本服务（OPPO 接口可能不可靠）
                    Logger.d("看门狗检查：运行时列表仍含本服务，不提醒") // §5.40 C2 静默路径可观测
                } else { // 两侧均不在连，进入宽限复查
                    delay(3_000L) // 宽限 3 秒：进程刚被拉起时服务绑定可能滞后，避免误报
                    if (SkipAccessibilityService.instance != null) { // 宽限后已连上
                        Logger.d("看门狗检查：宽限后服务已连上，不提醒") // §5.40 C2 静默路径可观测
                    } else if (isServiceBoundRuntime(ctx)) { // 宽限后运行时已恢复
                        Logger.d("看门狗检查：宽限后运行时已恢复，不提醒") // §5.40 C2 静默路径可观测
                    } else if (tryAutoFix(ctx)) { // §10.6 P1-1：已授权场景先程序化自动恢复，恢复成功则静默结束
                        Logger.i("看门狗检查：fixA11y 自动恢复成功，无需提醒") // 记录自恢复成功
                    } else { // 确认掉绑，发引导通知
                        // §5.40 E1：亮屏/解锁也触发检查，5 分钟内只提醒一次，防止频繁解锁重复打扰
                        val now = System.currentTimeMillis() // 当前时间
                        if (now - lastA11yNotifyAt < NOTIFY_MIN_INTERVAL_MS) { // 间隔内已提醒过
                            Logger.d("看门狗检查：5 分钟内已提醒过，跳过") // §5.40 C2 静默路径可观测
                        } else { // 冷却已过
                            lastA11yNotifyAt = now // 更新上次提醒时间
                            Logger.w("看门狗：服务未运行（无论用户关闭或系统移除），发送恢复引导通知") // 记录掉绑事件
                            sendRecoverNotification(ctx) // 发送引导通知
                        }
                    }
                }
            }
            // ---- 通知监听掉绑检查（§10.4 任务⑦，与无障碍检查共用 5 分钟防骚扰冷却） ----
            checkNotificationListener(ctx) // 通知监听段（内部自带完整护栏）
        }.onFailure { // 异常记录日志；协程取消不是故障，必须继续抛出，避免误记为业务异常
            if (it is kotlinx.coroutines.CancellationException) throw it
            Logger.w("看门狗检查异常", it)
        } // 异常记录日志
    }

    /**
     * 通知监听健康检查：委托给 [ListenerHealthCoordinator]。
     *
     * 历史做法是“instance 为空 → requestRebind → 3 秒再看 instance → 发通知”，在 ColorOS 上
     * requestRebind 成功 0 次，且 instance 可能残留导致误判健康。现在由协调器用
     * “系统 enabled + activeNotifications() 探针 + 持久化退避”统一判定，这里只负责触发。
     */
    private suspend fun checkNotificationListener(ctx: Context) { // 通知监听掉绑检查
        if (!App.get().settings.notificationEnabled.first()) return // 功能未启用，不打扰
        ListenerHealthCoordinator.check(ctx, "watchdog") // 统一健康检查（内部含调度与告警）
    }

    /**
     * 程序化自动恢复尝试（§10.6 P1-1）：已授权 WRITE_SECURE_SETTINGS 或 Shizuku 可用时
     * 执行 fixA11y 并复查（fixA11y 内部自动选择通道）。
     *
     * @return true 表示恢复成功（调用方可跳过告警）；false 表示未授权/指令失败/复查未恢复
     */
    private suspend fun tryAutoFix(ctx: Context): Boolean { // 自动恢复尝试
        // 前置：两条特权通道任一可用（未授权直接失败，走人工引导路径）
        if (!A11yFixer.hasSecureSettingsPermission(ctx) && !A11yFixer.isShizukuAvailable()) { // 双通道均不可用
            return false // 直接失败（多数用户路径）
        }
        val ok = A11yFixer.fixA11yService(ctx) // 执行修复（内部含移除→延时→加回）
        if (!ok) return false // 指令失败
        delay(3_000L) // 等待系统完成异步重绑
        return SkipAccessibilityService.instance != null || isServiceBoundRuntime(ctx) // 复查任一标志恢复即成功
    }

    /** AccessibilityManager 运行时已启用服务列表中是否包含本服务（真正绑定成功的标志）。 */
    private fun isServiceBoundRuntime(ctx: Context): Boolean = runCatching { // 异常时回退 false（按未绑定处理，更保守地提醒）
        val am = ctx.getSystemService(AccessibilityManager::class.java) ?: return@runCatching false // 取无障碍管理器
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK) // 取运行时已启用服务列表
            ?.any { it.resolveInfo?.serviceInfo?.packageName == ctx.packageName } // 任一项包名匹配即视为已绑定
            ?: false // 列表为空视为未绑定
    }.getOrDefault(false) // 异常回退 false

    /** 发送"服务未运行"高优先级通知，点击直达系统无障碍设置页。§10.6 P1-2：已授权时附"一键恢复"按钮。 */
    private fun sendRecoverNotification(ctx: Context) { // 发送恢复通知方法
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return // 取通知管理器
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply { // 直达系统无障碍设置页
            flags = Intent.FLAG_ACTIVITY_NEW_TASK // 新任务栈（Worker/后台上下文无界面，必须）
        }
        val pi = PendingIntent.getActivity( // 构造点击跳转
            ctx, 1001, intent, // requestCode 用固定值区分于跳过通知
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT // Android 12+ 必须不可变
        )
        val builder = NotificationCompat.Builder(ctx, App.CHANNEL_WATCHDOG) // 使用看门狗专属渠道
            .setContentTitle(ctx.getString(R.string.notification_watchdog_title)) // 标题
            .setContentText(ctx.getString(R.string.notification_watchdog_text)) // 正文
            .setStyle(NotificationCompat.BigTextStyle() // 大文本样式，完整展示说明
                .bigText(ctx.getString(R.string.notification_watchdog_text))) // 正文
            .setSmallIcon(android.R.drawable.stat_sys_warning) // 警告样式小图标
            .setContentIntent(pi) // 点击跳转无障碍设置
            .setAutoCancel(true) // 点击后自动消失
            .setPriority(NotificationCompat.PRIORITY_HIGH) // 高优先级（兼容 8.0 以下）
        // §10.6 P1-2 + P2-3：特权通道可用（直写授权或 Shizuku）的用户，附"一键恢复"按钮
        if (A11yFixer.hasSecureSettingsPermission(ctx) || A11yFixer.isShizukuAvailable()) { // 任一通道可用
            val fixIntent = Intent(ctx, FixA11yReceiver::class.java) // 一键修复广播
            val fixPi = PendingIntent.getBroadcast( // 广播 PendingIntent
                ctx, 1003, fixIntent, // requestCode 独立（1001=跳设置/1002=通知监听）
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT // Android 12+ 必须不可变
            )
            builder.addAction(0, ctx.getString(R.string.notification_fix_action), fixPi) // 添加一键恢复按钮
        }
        runCatching { nm.notify(NOTIFY_ID, builder.build()) } // 固定 ID 发送，覆盖旧通知不堆积
    }

    /** 无障碍引导通知（通知监听的告警由 ListenerHealthCoordinator 统一发送，避免双通道重复）。 */
}

/**
 * 周期看门狗 Worker：由 WorkManager 每 15 分钟拉起一次，复用 [ServiceWatchdog.checkOnce] 的检查逻辑。
 */
class ServiceWatchdogWorker( // 看门狗 Worker 类
    context: Context, // 上下文（WorkManager 注入）
    params: WorkerParameters // Worker 参数
) : CoroutineWorker(context, params) { // 继承协程 Worker

    override suspend fun doWork(): Result { // 入口：周期检查
        ServiceWatchdog.checkOnce(applicationContext) // 复用检查逻辑（内部已兜底不抛异常）
        return Result.success() // 无论检查结果如何都算任务成功（下个周期继续）
    }
}
