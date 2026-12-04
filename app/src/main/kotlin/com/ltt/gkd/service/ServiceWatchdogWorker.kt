package com.ltt.gkd.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.SystemClock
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong


/**
 * 无障碍服务看门狗。
 *
 * 背景：真机实测（OnePlus/ColorOS）发现服务崩溃或进程被系统回收后，系统可能不再自动重绑
 * （dumpsys accessibility 显示 Crashed services 常驻，甚至直接从启用列表移除），
 * 此后广告跳过完全失效且用户无感知——这正是"广告没跳过"的头号原因。
 * 应用侧无法强制重绑无障碍服务（需要系统级权限），故看门狗的职责是：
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
    const val NOTIFY_ID = 2001 // 固定通知 ID 常量
    /** 恢复通知最小重复间隔（毫秒，§5.40 E1）：亮屏也会触发检查，防频繁解锁重复打扰；周期 Worker 15 分钟不受影响。 */
    private const val NOTIFY_MIN_INTERVAL_MS = 5 * 60 * 1000L // 5 分钟内只提醒一次
    /** §5.59 P0-2：启用但未绑定（crashed 态）的怀疑计时阈值——首次发现静默记录，持续超阈值才告警（瞬态绑定竞态不误报）。 */
    private const val SUSPECT_ALERT_MS = 30 * 60 * 1000L // 30 分钟内持续未绑定才告警
    /**
     * §5.59 P1-1：自动修复（fixA11y）最小间隔。
     *
     * 2026-11-19 调整：2 分钟 → 8 秒。真机日志显示敏感场景（银行/扫码/设置）结束后
     * 系统会自行解除保护，但 2 分钟节流 + 路径A 5 分钟冷却叠加，最坏要等 6 分钟才恢复。
     * 真正的防刷职责下沉到 [A11yFixer] 的自适应退避（连续被系统关闭时才拉长间隔），
     * 这里只保留"防止同一轮多处调用重复触发"的最小间隔。
     */
    private const val FIX_MIN_INTERVAL_MS = 8_000L // 8 秒
    /**
     * 修复结果确认超时（毫秒）。
     *
     * 对齐 GKD `awaitA11yBinding`：不再盲等固定 3 秒，而是轮询真实连接时刻。
     * 真机实证写入后 13~47ms 即重绑，2 秒足够；超时才判失败，避免误报触发二次写入。
     */
    private const val A11Y_CONFIRM_TIMEOUT_MS = 2_000L // 修复确认超时
    /** 上次发送无障碍恢复通知的时间戳（毫秒）；与监听告警冷却分离，互不压制。 */
    @Volatile private var lastA11yNotifyAt = 0L // 上次无障碍提醒时间（进程内去重）
    /**
     * 上次修复尝试时间戳（毫秒），持久化 + 原子闸门（S3）。
     *
     * 原实现是进程内 @Volatile Long：设计前提却是"进程随时被杀"，杀后闸门清零，
     * 多入口会同时写 Secure 设置（审查 P0-#14）。改为 prefs 播种 + CAS 占用。
     */
    private val fixGate = AtomicLong(0L) // 修复节流闸门（毫秒时间戳）
    /** 进程级修复作用域：onUnbind 时服务作用域已取消，修复不能挂在服务生命周期上。 */
    private val fixScope = CoroutineScope(SupervisorJob() + Dispatchers.IO) // 进程级作用域
    /**
     * 恢复通知发送前的静默确认时长（毫秒）。
     *
     * 实测 134 条恢复通知中 40 条在 60 秒内自愈——系统重绑竞态造成的误报。
     * 先等 60 秒再复查一次，仍然未连接才真正打扰用户。
     */
    private const val RECOVER_CONFIRM_DELAY_MS = 60_000L // 恢复通知确认等待
    /** 是否有一次"延迟确认后发通知"在途，防并发检查重复排队。 */
    private val notifyPending = AtomicBoolean(false) // 通知排队标记

    /** 怀疑状态持久化文件（§5.59：进程被杀后怀疑计时必须跨进程存活，内存变量会被清零）。 */
    private const val PREFS_NAME = "watchdog_state" // SharedPreferences 文件名
    private const val KEY_A11Y_SUSPECT = "a11y_suspect_since" // 怀疑起始时间键
    private const val KEY_LAST_FIX_AT = "last_fix_at" // 上次修复尝试时间键（S3 持久化节流）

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
                clearA11ySuspect(ctx) // §5.59：健康则清除怀疑状态
                cancelRecoverNotification(ctx) // §5.59：健康则清残留告警（自愈后旧告警不再悬置）
                Logger.d("看门狗检查：服务在连，无需提醒") // §5.40 C2 静默路径可观测
            } else { // 无障碍服务不在连，走完整检查链
                val now = System.currentTimeMillis() // 当前时间
                // §5.59 P1-1：特权通道可用时先自动修复（2 分钟节流），修复成功免告警
                if (tryAutoFix(ctx, now)) { // 自动修复并已确认恢复
                    clearA11ySuspect(ctx) // 清怀疑
                    cancelRecoverNotification(ctx) // 清告警
                    Logger.i("看门狗：fixA11y 自动修复成功，服务已恢复") // 记录恢复
                } else if (isServiceBoundRuntime(ctx)) { // 设置侧仍启用但未绑定
                    // §5.59 P0-2：vivo 实证——"启用但未绑定"（crashed 态）曾被"运行时列表仍含本服务"
                    // 分支吞掉，断服 14 小时零告警。改为持久化怀疑计时：首次发现静默记录，
                    // 持续超阈值才告警（瞬态绑定竞态不误报，跨进程持久化不受被杀影响）。
                    val suspectSince = loadA11ySuspectSince(ctx) // 读持久化怀疑起始时间
                    if (suspectSince == 0L) { // 首次发现
                        saveA11ySuspectSince(ctx, now) // 记录起始时间
                        Logger.w("看门狗：服务启用但未绑定（疑似 crashed 态），开始怀疑计时 ${SUSPECT_ALERT_MS / 60000} 分钟") // 记录事件
                    } else if (now - suspectSince >= SUSPECT_ALERT_MS) { // 怀疑超阈值
                        Logger.w("看门狗：服务启用但未绑定持续超 ${SUSPECT_ALERT_MS / 60000} 分钟，发送恢复引导通知") // 记录事件
                        maybeNotifyA11y(ctx, now) // 冷却内去重后发告警
                    } else { // 怀疑计时中
                        Logger.d("看门狗：服务启用但未绑定，怀疑计时 ${(now - suspectSince) / 60000} 分钟") // §5.40 C2 静默路径可观测
                    }
                } else { // 两侧均不在连（用户关闭或系统移除），进入宽限复查
                    delay(3_000L) // 宽限 3 秒：进程刚被拉起时服务绑定可能滞后，避免误报
                    if (SkipAccessibilityService.instance != null) { // 宽限后已连上
                        clearA11ySuspect(ctx) // 清怀疑
                        cancelRecoverNotification(ctx) // 清告警
                        Logger.d("看门狗检查：宽限后服务已连上，不提醒") // §5.40 C2 静默路径可观测
                    } else if (isServiceBoundRuntime(ctx)) { // 宽限后转为"启用但未绑定"（crashed 态）
                        val suspectSince = loadA11ySuspectSince(ctx) // 读怀疑起始
                        if (suspectSince == 0L) saveA11ySuspectSince(ctx, now) // 首次则记录
                        Logger.d("看门狗检查：宽限后转为启用但未绑定，进入怀疑计时") // §5.40 C2 静默路径可观测
                    } else { // 确认掉绑（设置侧也未启用），发引导通知
                        clearA11ySuspect(ctx) // 用户主动关闭/系统移除场景，怀疑态不适用
                        maybeNotifyA11y(ctx, now) // 冷却内去重后发告警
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
     * 掉绑当场触发一次修复（由 [SkipAccessibilityService.onUnbind] 调用）。
     *
     * 诊断包实证：写入 Secure 设置后系统 13~47ms 即重绑，而轮询路径最短 8 秒、
     * 长则 30 秒（quick check）。onUnbind 是唯一零延迟的掉绑信号，值得单独一条通道；
     * 8 秒节流与 A11yFixer 的自适应退避共同防止"修复-移除"循环被这条通道放大。
     *
     * @param context 任意上下文（内部转 applicationContext，避免持有服务引用）
     */
    fun requestImmediateFix(context: Context) { // 掉绑即时修复入口（非挂起）
        val appContext = context.applicationContext // 进程级上下文
        fixScope.launch { // 挂在进程级作用域：服务作用域此时已取消
            runCatching {
                val now = System.currentTimeMillis() // 当前墙钟
                val privileged = A11yFixer.hasSecureSettingsPermission(appContext) ||
                    A11yFixer.isShizukuAvailable() // 特权通道可用性（不在 onUnbind 里尝试 Shizuku 授权）
                if (!privileged) { // 无特权通道
                    Logger.d("event=a11y_unbind_fix skip reason=no_privilege") // 记录跳过
                    return@launch // 交给告警路径
                }
                if (SkipAccessibilityService.instance != null) { // 已连上（别的通道刚修好）
                    Logger.d("event=a11y_unbind_fix skip reason=connected") // 记录
                    return@launch // 不占用修复窗口
                }
                if (!acquireFixSlot(appContext, now, privileged)) { // 节流闸门
                    Logger.d("event=a11y_unbind_fix skip reason=throttled") // 记录跳过
                    return@launch
                }
                val startedAt = SystemClock.elapsedRealtime() // 单调时钟起点
                val executed = A11yFixer.fixA11yService(appContext) // 写设置
                val connected = executed && awaitA11yConnected(startedAt, A11Y_CONFIRM_TIMEOUT_MS) // 确认真实重绑
                Logger.i("event=a11y_unbind_fix executed=$executed connected=$connected") // 结构化结果
            }.onFailure { Logger.w("onUnbind 立即修复失败", it) } // 兜底
        }
    }

    /**
     * 离开敏感场景时的即时修复（2026-12-03，由 [FreezeProbe] 的空窗打点触发）。
     *
     * 真机实测：离开系统设置页后要再等约 8 秒才写回——敏感场景内被门控跳过的尝试同样占用了
     * 8 秒节流窗口，离开后只能等下一轮轮询。门控跳过并未真正写入设置，不应让用户再等一整轮，
     * 故本入口不占节流窗口；防"写回→被移除"循环仍由 A11yFixer 的自适应退避与 mutex 保证。
     */
    suspend fun fixOnSceneExit(ctx: Context, from: String?, to: String?, resetBackoff: Boolean) {
        if (SkipAccessibilityService.instance != null) return // 已连上
        if (!A11yFixer.hasSecureSettingsPermission(ctx)) return // 无直写权限交给原有通道
        // 新逻辑：退避是为"同一场景内反复被移除"准备的，换了场景就清零，不让上一场景的档位拖慢恢复
        if (resetBackoff) A11yFixer.resetBackoff(ctx)
        val startedAt = SystemClock.elapsedRealtime() // 单调时钟起点
        val executed = A11yFixer.fixA11yService(ctx) // 写设置（内部仍走敏感门控与退避）
        val connected = executed && awaitA11yConnected(startedAt, A11Y_CONFIRM_TIMEOUT_MS)
        Logger.i(
            "event=a11y_scene_exit_fix from=$from to=$to reset=$resetBackoff " +
                "executed=$executed connected=$connected cost=${SystemClock.elapsedRealtime() - startedAt}"
        )
    }

    /**
     * 原子占用一次修复机会（S3：持久化 + CAS）。
     *
     * 原实现"读 lastFixAt → 判定 → 写 lastFixAt"三步非原子，多入口并发可双写 Secure 设置
     * （审查 P0-#14）；且闸门在内存，进程被杀后清零。现在以 prefs 值为初值做 CAS。
     */
    private fun acquireFixSlot(ctx: Context, now: Long, privileged: Boolean): Boolean {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) // 持久化文件
        fixGate.compareAndSet(0L, prefs.getLong(KEY_LAST_FIX_AT, 0L)) // 首次用持久化值播种
        while (true) {
            val cur = fixGate.get() // 当前闸门
            if (cur > now) { // 系统时间被回拨：重置闸门，避免永远被节流
                fixGate.set(now) // 重置
                continue // 重新判定
            }
            if (!KeepAlivePolicy.shouldAttemptA11yFix( // 纯策略判定
                    a11yConnected = false, // 调用前提即未连接
                    privilegedAvailable = privileged, // 特权可用
                    now = now, // 当前时间
                    lastFixAt = cur, // 上次尝试
                    minIntervalMs = FIX_MIN_INTERVAL_MS // 节流窗口
                )
            ) return false // 窗口内，拒绝
            if (fixGate.compareAndSet(cur, now)) { // 抢占成功
                prefs.edit().putLong(KEY_LAST_FIX_AT, now).apply() // 持久化（杀进程后仍生效）
                return true // 允许本次修复
            }
        }
    }

    /**
     * 等待无障碍服务真正连上。
     *
     * 不用 `instance != null`：系统复用实例重绑时引用可能尚未更新，且 UI 侧 connected
     * 在"新实例已连、旧实例后断"的窗口里保持 true，会假确认。以单调时钟的
     * [SkipAccessibilityService.lastConnectedAt] 与修复起点比较，才是"这次修复生效了"。
     */
    private suspend fun awaitA11yConnected(startedAtElapsed: Long, timeoutMs: Long): Boolean {
        val deadline = startedAtElapsed + timeoutMs // 截止时刻
        while (SystemClock.elapsedRealtime() < deadline) { // 轮询到超时
            if (SkipAccessibilityService.lastConnectedAt > startedAtElapsed) return true // 本次修复后连上了
            delay(50L) // 50ms 粒度：写入通常 13~47ms 生效
        }
        return SkipAccessibilityService.lastConnectedAt > startedAtElapsed // 最后一次判定
    }

    /**
     * 尝试程序化自动修复无障碍服务（§5.59 P1-1，供 checkOnce 与 KeepAliveService 轮询共用）。
     *
     * 前提：特权通道可用（WRITE_SECURE_SETTINGS 直写或 Shizuku）+ 距上次尝试已过 [FIX_MIN_INTERVAL_MS]。
     * 执行后等待真实重绑（最多 [A11Y_CONFIRM_TIMEOUT_MS]），返回是否已恢复。
     */
    suspend fun tryAutoFix(ctx: Context, now: Long): Boolean { // 自动修复入口
        if (SkipAccessibilityService.instance != null) return true // 已连上：不消耗 8 秒修复窗口
        val privileged = A11yFixer.hasSecureSettingsPermission(ctx) || A11yFixer.isShizukuAvailable() // 特权通道可用性
        if (!acquireFixSlot(ctx, now, privileged)) return false // 节流窗口内直接返回
        Logger.i("看门狗：特权通道可用，尝试 fixA11y 自动修复") // 记录尝试
        val startedAt = SystemClock.elapsedRealtime() // 单调时钟起点
        val executed = A11yFixer.fixA11yService(ctx) // 执行修复（写系统设置）
        if (!executed) return false // 指令未执行成功直接返回
        return awaitA11yConnected(startedAt, A11Y_CONFIRM_TIMEOUT_MS) // 超时等待确认
    }

    /** 无障碍告警发送（§5.40 E1：5 分钟冷却去重；§5.63：先等 60 秒确认，过滤自愈误报）。 */
    private suspend fun maybeNotifyA11y(ctx: Context, now: Long) { // 冷却去重后发告警
        if (now - lastA11yNotifyAt < NOTIFY_MIN_INTERVAL_MS) { // 间隔内已提醒过
            Logger.d("看门狗检查：5 分钟内已提醒过，跳过") // §5.40 C2 静默路径可观测
            return // 跳过
        }
        if (!notifyPending.compareAndSet(false, true)) { // 已有一次确认在途
            Logger.d("看门狗检查：恢复通知确认已排队，跳过本次") // 静默路径可观测
            return // 防并发重复排队
        }
        try {
            delay(RECOVER_CONFIRM_DELAY_MS) // 先静默等待：多数掉绑会在这段时间内被系统自动重绑
            if (SkipAccessibilityService.instance != null) { // 已自愈
                Logger.i("看门狗：${RECOVER_CONFIRM_DELAY_MS / 1000}s 确认窗口内服务已恢复，不打扰用户")
                return // 不发通知
            }
            val at = System.currentTimeMillis() // 等待后的时间（冷却重新判定）
            if (at - lastA11yNotifyAt < NOTIFY_MIN_INTERVAL_MS) return // 等待期间已有其它路径提醒过
            lastA11yNotifyAt = at // 更新上次提醒时间
            Logger.w("看门狗：服务未运行（无论用户关闭或系统移除），发送恢复引导通知") // 记录掉绑事件
            sendRecoverNotification(ctx) // 发送引导通知
        } finally {
            notifyPending.set(false) // 释放排队标记
        }
    }

    // ---- §5.59 P0-2 怀疑状态持久化（跨进程存活） ----
    private fun loadA11ySuspectSince(ctx: Context): Long = // 读怀疑起始时间
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getLong(KEY_A11Y_SUSPECT, 0L) // 缺省 0

    private fun saveA11ySuspectSince(ctx: Context, v: Long) { // 写怀疑起始时间
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putLong(KEY_A11Y_SUSPECT, v).apply() // 异步落盘
    }

    private fun clearA11ySuspect(ctx: Context) { // 清除怀疑状态
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) // 取偏好文件
        if (prefs.getLong(KEY_A11Y_SUSPECT, 0L) != 0L) { // 有残留才写（避免无意义磁盘 IO）
            prefs.edit().remove(KEY_A11Y_SUSPECT).apply() // 移除键
        }
    }

    /** 清除无障碍恢复告警通知（服务已健康或用户已处理）。 */
    private fun cancelRecoverNotification(ctx: Context) { // 清告警
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFY_ID) } // 固定 ID 取消
    }

    /**
     * 通知监听健康检查：委托给 [ListenerHealthCoordinator]。
     *
     * 历史做法是“instance 为空 → requestRebind → 3 秒再看 instance → 发通知”，在 ColorOS 上
     * requestRebind 成功 0 次，且 instance 可能残留导致误判健康。现在由协调器用
     * “系统 enabled + activeNotifications() 探针 + 持久化退避”统一判定，这里只负责触发。
     *
     * 功能开关判断已收敛进 [ListenerHealthCoordinator.check]（关闭时顺带撤销常驻告警
     * 并取消闹钟）；此处不再重复判断，否则提前 return 会让收尾兜底永远走不到。
     */
    private suspend fun checkNotificationListener(ctx: Context) { // 通知监听掉绑检查
        ListenerHealthCoordinator.check(ctx, "watchdog") // 统一健康检查（内部含开关判定/调度/告警/收尾）
    }

    /** AccessibilityManager 运行时已启用服务列表中是否包含本服务（真正绑定成功的标志）。 */
    private fun isServiceBoundRuntime(ctx: Context): Boolean = runCatching { // 异常时回退 false（按未绑定处理，更保守地提醒）
        val am = ctx.getSystemService(AccessibilityManager::class.java) ?: return@runCatching false // 取无障碍管理器
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK) // 取运行时已启用服务列表
            ?.any { it.resolveInfo?.serviceInfo?.packageName == ctx.packageName } // 任一项包名匹配即视为已绑定
            ?: false // 列表为空视为未绑定
    }.getOrDefault(false) // 异常回退 false

    /**
     * 发送"服务未运行"告警通知（§5.59 P0-2 升级：不可滑除 + 特权通道可用时附"一键恢复"按钮）。
     *
     * 点击正文直达系统无障碍设置页；服务恢复后由 [checkOnce] 健康分支自动清除，
     * 因此不可滑除不会造成永久残留。
     */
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
            .setOngoing(true) // §5.59：不可滑除——服务恢复前告警持续可见（恢复后由健康分支清除）
            .setPriority(NotificationCompat.PRIORITY_HIGH) // 高优先级（兼容 8.0 以下）
        // §5.59 P1-1：特权通道可用（直写授权或 Shizuku）时附"一键恢复"按钮——点按钮走 FixA11yReceiver
        // 执行 fixA11y 程序化重绑；未授权用户看不到按钮，点正文进设置页手动开启。
        if (A11yFixer.hasSecureSettingsPermission(ctx) || A11yFixer.isShizukuAvailable()) { // 任一通道可用
            val fixIntent = Intent(ctx, FixA11yReceiver::class.java) // 一键修复广播
            val fixPi = PendingIntent.getBroadcast( // 广播 PendingIntent
                ctx, 1003, fixIntent, // requestCode 独立（1001=跳设置/1002=通知监听/1003=一键恢复）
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
