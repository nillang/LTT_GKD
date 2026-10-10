package com.ltt.gkd.service // 包声明：本文件属于服务包 com.ltt.gkd.service

import android.accessibilityservice.AccessibilityServiceInfo // 导入 AccessibilityServiceInfo，查询运行中无障碍服务
import android.view.accessibility.AccessibilityManager // 导入 AccessibilityManager，查询系统无障碍状态
import android.app.NotificationManager // 导入 NotificationManager，发送恢复引导通知
import android.app.PendingIntent // 导入 PendingIntent，通知点击跳转
import android.content.Context // 导入 Context
import android.content.Intent // 导入 Intent，跳转系统无障碍设置
import android.provider.Settings // 导入 Settings，跳转无障碍设置页
import androidx.core.app.NotificationCompat // 导入 NotificationCompat，构造通知
import androidx.core.app.NotificationManagerCompat // 导入 NotificationManagerCompat，通知访问授权列表检测（§10.4 任务⑦）
import androidx.work.CoroutineWorker // 导入协程 Worker
import androidx.work.ExistingPeriodicWorkPolicy // 导入周期任务复用策略
import androidx.work.ExistingWorkPolicy // 导入一次性任务复用策略（快速复核，§5.40 E1）
import androidx.work.OneTimeWorkRequestBuilder // 导入一次性任务构造器（快速复核，§5.40 E1）
import androidx.work.PeriodicWorkRequestBuilder // 导入周期任务构造器
import androidx.work.WorkManager // 导入 WorkManager 入口
import androidx.work.WorkerParameters // 导入 Worker 参数
import com.ltt.gkd.App // 导入 App，取通知渠道 ID
import com.ltt.gkd.R // 导入 R，通知文案资源
import com.ltt.gkd.notification.service.FoxNotificationListener // 导入通知监听服务（掉绑检测，§10.4 任务⑦）
import com.ltt.gkd.util.Logger // 导入日志工具
// SkipAccessibilityService 与本文件同包（com.ltt.gkd.service），无需 import
import kotlinx.coroutines.delay // 导入 delay，双重确认前的宽限等待
import kotlinx.coroutines.flow.first // 导入 first，读通知管理总开关首值（§10.4 任务⑦）
import java.util.concurrent.TimeUnit // 导入时间单位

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
    private const val NOTIFY_ID = 2001 // 固定通知 ID 常量
    /** 通知监听掉绑引导通知的固定 ID（§10.4 任务⑦，独立 ID 与无障碍提醒并存不覆盖）。 */
    private const val NOTIFY_ID_NOTIF = 2002 // 通知监听提醒固定 ID
    /** 恢复通知最小重复间隔（毫秒，§5.40 E1）：亮屏也会触发检查，防频繁解锁重复打扰；周期 Worker 15 分钟不受影响。 */
    private const val NOTIFY_MIN_INTERVAL_MS = 5 * 60 * 1000L // 5 分钟内只提醒一次
    /** 上次发送恢复通知的时间戳（毫秒，§5.40 E1）。 */
    @Volatile private var lastNotifyAt = 0L // 上次提醒时间（进程内去重）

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
                    } else { // 确认掉绑，发引导通知
                        // §5.40 E1：亮屏/解锁也触发检查，5 分钟内只提醒一次，防止频繁解锁重复打扰
                        val now = System.currentTimeMillis() // 当前时间
                        if (now - lastNotifyAt < NOTIFY_MIN_INTERVAL_MS) { // 间隔内已提醒过
                            Logger.d("看门狗检查：5 分钟内已提醒过，跳过") // §5.40 C2 静默路径可观测
                        } else { // 冷却已过
                            lastNotifyAt = now // 更新上次提醒时间
                            Logger.w("看门狗：服务未运行（无论用户关闭或系统移除），发送恢复引导通知") // 记录掉绑事件
                            sendRecoverNotification(ctx) // 发送引导通知
                        }
                    }
                }
            }
            // ---- 通知监听掉绑检查（§10.4 任务⑦，与无障碍检查共用 5 分钟防骚扰冷却） ----
            checkNotificationListener(ctx) // 通知监听段（内部自带完整护栏）
        }.onFailure { Logger.w("看门狗检查异常", it) } // 异常记录日志
    }

    /**
     * 通知监听掉绑检查（§10.4 任务⑦）。
     *
     * 判定条件（三者同时满足才提醒）：
     * 1. 用户已开启"通知管理"总开关（未开启不打扰——功能未启用不存在"掉绑"概念）；
     * 2. 系统通知访问授权列表含本包（用户没撤销授权，是系统解绑/进程被杀导致掉线）；
     * 3. 监听服务实例为 null（宽限 3 秒复查后仍不在连）。
     *
     * 提醒复用 [lastNotifyAt] 冷却（与无障碍共用 5 分钟防骚扰）与独立通知 ID。
     */
    private suspend fun checkNotificationListener(ctx: Context) { // 通知监听掉绑检查
        // 条件 1：总开关未开启直接返回（未启用功能不提醒）
        if (!App.get().settings.notificationEnabled.first()) return // 功能未启用
        // 条件 3（先查实例，在连直接返回）：监听在连
        if (FoxNotificationListener.instance != null) return // 一切正常
        // 条件 2：系统授权列表不含本包（用户主动撤销）不提醒
        if (!NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)) return // 未授权不打扰
        // 三条件初步满足，宽限 3 秒复查（授权后/进程拉起瞬间绑定可能滞后）
        delay(3_000L) // 宽限等待
        if (FoxNotificationListener.instance != null) { // 宽限后已连上
            Logger.d("看门狗检查：通知监听宽限后已连上，不提醒") // 静默路径可观测
            return // 正常
        }
        // 确认掉绑，冷却检查（与无障碍掉绑共用 lastNotifyAt，防两类提醒叠加打扰）
        val now = System.currentTimeMillis() // 当前时间
        if (now - lastNotifyAt < NOTIFY_MIN_INTERVAL_MS) { // 冷却内
            Logger.d("看门狗检查：通知监掉绑提醒在冷却内，跳过") // 静默路径可观测
            return // 跳过
        }
        lastNotifyAt = now // 更新上次提醒时间
        Logger.w("看门狗：通知监听已断开（已授权且开关开启），发送恢复引导通知") // 记录掉绑事件
        sendNotifRecoverNotification(ctx) // 发送通知监听引导通知
    }

    /** AccessibilityManager 运行时已启用服务列表中是否包含本服务（真正绑定成功的标志）。 */
    private fun isServiceBoundRuntime(ctx: Context): Boolean = runCatching { // 异常时回退 false（按未绑定处理，更保守地提醒）
        val am = ctx.getSystemService(AccessibilityManager::class.java) ?: return@runCatching false // 取无障碍管理器
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK) // 取运行时已启用服务列表
            ?.any { it.resolveInfo?.serviceInfo?.packageName == ctx.packageName } // 任一项包名匹配即视为已绑定
            ?: false // 列表为空视为未绑定
    }.getOrDefault(false) // 异常回退 false

    /** 发送"服务未运行"高优先级通知，点击直达系统无障碍设置页。 */
    private fun sendRecoverNotification(ctx: Context) { // 发送恢复通知方法
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return // 取通知管理器
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply { // 直达系统无障碍设置页
            flags = Intent.FLAG_ACTIVITY_NEW_TASK // 新任务栈（Worker/后台上下文无界面，必须）
        }
        val pi = PendingIntent.getActivity( // 构造点击跳转
            ctx, 1001, intent, // requestCode 用固定值区分于跳过通知
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT // Android 12+ 必须不可变
        )
        val n = NotificationCompat.Builder(ctx, App.CHANNEL_WATCHDOG) // 使用看门狗专属渠道
            .setContentTitle(ctx.getString(R.string.notification_watchdog_title)) // 标题
            .setContentText(ctx.getString(R.string.notification_watchdog_text)) // 正文
            .setStyle(NotificationCompat.BigTextStyle() // 大文本样式，完整展示说明
                .bigText(ctx.getString(R.string.notification_watchdog_text))) // 正文
            .setSmallIcon(android.R.drawable.stat_sys_warning) // 警告样式小图标
            .setContentIntent(pi) // 点击跳转无障碍设置
            .setAutoCancel(true) // 点击后自动消失
            .setPriority(NotificationCompat.PRIORITY_HIGH) // 高优先级（兼容 8.0 以下）
            .build() // 构建通知
        runCatching { nm.notify(NOTIFY_ID, n) } // 固定 ID 发送，覆盖旧通知不堆积
    }

    /**
     * 发送"通知监听已断开"高优先级通知（§10.4 任务⑦），点击直达系统通知使用权设置页。
     */
    private fun sendNotifRecoverNotification(ctx: Context) { // 发送通知监听恢复通知方法
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return // 取通知管理器
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply { // 直达系统通知使用权列表
            flags = Intent.FLAG_ACTIVITY_NEW_TASK // 新任务栈（后台上下文无界面，必须）
        }
        val pi = PendingIntent.getActivity( // 构造点击跳转
            ctx, 1002, intent, // requestCode 独立于无障碍提醒（1001）
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT // Android 12+ 必须不可变
        )
        val n = NotificationCompat.Builder(ctx, App.CHANNEL_WATCHDOG) // 复用看门狗渠道（高重要性）
            .setContentTitle(ctx.getString(R.string.notification_notif_watchdog_title)) // 标题
            .setContentText(ctx.getString(R.string.notification_notif_watchdog_text)) // 正文
            .setStyle(NotificationCompat.BigTextStyle() // 大文本样式，完整展示说明
                .bigText(ctx.getString(R.string.notification_notif_watchdog_text))) // 正文
            .setSmallIcon(android.R.drawable.stat_sys_warning) // 警告样式小图标
            .setContentIntent(pi) // 点击跳转通知使用权设置
            .setAutoCancel(true) // 点击后自动消失
            .setPriority(NotificationCompat.PRIORITY_HIGH) // 高优先级（兼容 8.0 以下）
            .build() // 构建通知
        runCatching { nm.notify(NOTIFY_ID_NOTIF, n) } // 固定 ID 发送，覆盖旧通知不堆积
    }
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
