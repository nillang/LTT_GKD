package com.ltt.gkd

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Looper
import com.ltt.gkd.data.app.WhitelistStore
import com.ltt.gkd.data.history.SkipHistoryStore
import com.ltt.gkd.data.launch.AppLaunchStore
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.data.rule.RuleRepository
import com.ltt.gkd.data.subscription.OfficialSource
import com.ltt.gkd.data.subscription.SubscriptionStore
import com.ltt.gkd.data.subscription.SubscriptionSyncer
import com.ltt.gkd.notification.data.NotificationModeStore
import com.ltt.gkd.notification.data.NotificationRuleStore
import com.ltt.gkd.notification.data.NotificationStore
import com.ltt.gkd.notification.health.ListenerHealthCoordinator
import com.ltt.gkd.service.ServiceWatchdog
import com.ltt.gkd.service.SkipAccessibilityService
import com.ltt.gkd.util.CrashGuard
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * LTT_GKD 应用入口。
 *
 * 职责：
 * - 初始化全局单例：SettingsStore、WhitelistStore、SkipHistoryStore、RuleRepository、SubscriptionStore、Logger
 * - 注册通知渠道（服务保活 + 跳过事件）
 * - 提供 appScope 供全局协程使用
 *
 * 说明：[repo] 收敛为全局唯一实例，界面、无障碍服务、后台订阅 Worker 共用同一个仓库，
 * 这样后台同步写入的新规则能被运行中的服务即时看到（reload 后 StateFlow 对所有订阅者生效）。
 */
class App : Application() { // 继承 Application，作为整个应用的全局上下文

    /** 全局协程作用域（SupervisorJob 防止子协程异常导致全局取消）。 */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default) // 创建全局协程作用域，使用 SupervisorJob + Default 调度器

    /** 应用组件容器（R-M9）：统一持有各存储/仓库，新代码优先构造注入。 */
    lateinit var container: AppContainer  // 延迟初始化的组件容器
        private set  // 私有 setter，外部只读

    /** 全局设置存储（DataStore 偏好）。 */
    val settings: SettingsStore get() = container.settings  // 转发到容器

    /** 应用白名单（不对该应用执行跳过）。 */
    val whitelist: WhitelistStore get() = container.whitelist  // 转发到容器

    /** 跳过历史记录存储（JSONL 持久化 + 内存 StateFlow）。 */
    val history: SkipHistoryStore get() = container.history  // 转发到容器

    /** 应用打开记录存储（记录每次应用切到前台及其跳过结果）。 */
    val launchHistory: AppLaunchStore get() = container.launchHistory  // 转发到容器

    /** 全局规则仓库（三源合并），界面/服务/Worker 共用同一实例。 */
    val repo: RuleRepository get() = container.repo  // 转发到容器

    /** 全局订阅源存储（多源）。 */
    val subscriptions: SubscriptionStore get() = container.subscriptions  // 转发到容器

    /** 通知历史存储（§10.3 通知管理：JSONL 持久化 + 内存 StateFlow）。 */
    val notificationStore: NotificationStore get() = container.notificationStore  // 转发到容器

    /** 通知过滤规则存储（§10.3 通知管理：DataStore 单键 JSON 数组，UI/服务共用单实例）。 */
    val notificationRules: NotificationRuleStore get() = container.notificationRules  // 转发到容器

    /** 拦截模式存储（§10.5 N2-a：内置模式库加载 + 规则组装，UI/服务共用单实例）。 */
    val notificationModes: NotificationModeStore get() = container.notificationModes  // 转发到容器

    override fun onCreate() { // 应用启动时回调
        super.onCreate() // 调用父类 onCreate 完成基础初始化
        instance = this // 保存全局单例引用
        // 初始化全局组件容器（顺序无严格依赖，但 Logger 需读 settings.logEnabled）
        container = AppContainer(this) // 一次性构造所有存储/仓库
        Logger.init(this, settings.logEnabled) // 初始化日志工具（开关由调用方注入，Logger 不反向依赖 App）
        // D-M3：启动即记录构建身份，任何一份设备日志都能对回具体源码状态
        Logger.i(
            "build identity versionCode=${BuildConfig.VERSION_CODE} versionName=${BuildConfig.VERSION_NAME} " +
                "git=${BuildConfig.BUILD_GIT_SHA}${if (BuildConfig.BUILD_GIT_DIRTY) "-dirty" else ""} " +
                "src=${BuildConfig.BUILD_SOURCE_HASH} date=${BuildConfig.BUILD_DATE} seq=${BuildConfig.BUILD_SEQ}"
        )
        registerNotificationChannels() // 注册通知渠道
        setupCrashHandler() // 设置全局异常捕获，防止无障碍服务因未处理异常崩溃
        // 看门狗：服务崩溃/被系统回收后可能不再自动重绑（真机实测 ColorOS 上 Crashed 常驻甚至被移除），
        // 启动时立即检查一次 + 每 15 分钟周期检查，掉绑时发"点击重新开启"通知——G7 崩溃自恢复的最后兜底。
        ServiceWatchdog.ensureScheduled(this) // 排程看门狗周期任务（15 分钟）
        // §5.64：系统级闹钟与 WorkManager 并行——后者在国产 ROM 上常被延迟数小时，
        // 闹钟是进程被普通回收后仍能重新拉起执行自愈的通道（开机广播里也会再排一次）
        com.ltt.gkd.service.WatchdogAlarm.schedule(this)
        // S4：无无障碍兜底通道编排（默认关闭；仅当开关开启 + a11y 未连接 + Shizuku 可用时接管）
        com.ltt.gkd.automation.AutomationCoordinator.start(this)
        // 新版跳过引擎开关 → 进程级快照（处理器在无障碍服务连接时读取）
        appScope.launch {
            settings.newSkipEngine.collect { com.ltt.gkd.accessibility.scan.SkipEngineFlags.newEngine = it }
        }
        // 跨品牌自动学习的敏感场景：载入并发布到 ProtectedScenes（2026-12-04）
        com.ltt.gkd.service.LearnedScenes.init(this)
        // 新版掉线恢复开关 → 进程级快照（FreezeProbe 每次打点读取，即时生效）
        appScope.launch {
            settings.sceneSwitchRecovery.collect { com.ltt.gkd.service.RecoveryFlags.sceneSwitch = it }
        }
        appScope.launch { // 启动即检查一次（用户打开小狐即可发现服务未运行）
            ServiceWatchdog.checkOnce(this@App) // 复用周期任务的检查逻辑
            // 监听健康：开关判断已收敛进 check() 内部——开启则排程/重绑/告警，
            // 关闭则撤销常驻告警并取消闹钟。此处不再重复判断，否则关闭时走不到收尾
            ListenerHealthCoordinator.check(this@App, "app_start") // 启动即时判定（内部含排程）
        }
        registerScreenWatchdogReceiver() // 注册进程级亮屏看门狗触发器（§5.40 E1：解锁时顺带检查掉绑）
        seedOfficialSource() // 播种官方规则源（首次启动自动添加默认订阅地址并同步）
        // §5.64：已授权 Shizuku 但 WRITE_SECURE_SETTINGS 缺失（覆盖安装/换机后常见）时自动补授权。
        // 放在进程启动而非健康页，保证"用户从不打开健康页"也能自愈；无 Shizuku 时零成本空转。
        appScope.launch {
            runCatching {
                if (com.ltt.gkd.service.ShizukuController.hasPermission() &&
                    !com.ltt.gkd.service.A11yFixer.hasSecureSettingsPermission(this@App)
                ) {
                    com.ltt.gkd.service.A11yFixer.grantSelf(this@App)
                }
            }.onFailure { Logger.d("启动期 Shizuku 自授权失败，等待下次启动或手动触发", it) }
        }
    }

    /**
     * 注册进程级屏幕亮起/解锁广播接收器（§5.40 E1）。
     *
     * 背景：15 分钟周期看门狗对 ColorOS 静默移除服务响应偏慢（服务被移除后最长 15 分钟才提醒）；
     * 亮屏/解锁是最自然的"用户即将用手机"时机，顺带跑一次掉绑检查可把提醒提前到解锁瞬间。
     *
     * 为什么在 [App]（进程生命周期）注册而非无障碍服务内：服务自身的接收器随 onUnbind 注销，
     * 而看门狗恰恰要覆盖"服务已死、进程还活着"的场景；SCREEN_ON/USER_PRESENT 为受保护广播，
     * 只能动态注册。进程整体被杀时本接收器不存在，仍由 15 分钟周期 Worker 兜底。
     */
    private fun registerScreenWatchdogReceiver() { // 注册亮屏看门狗触发器
        runCatching { // 全程兜底：注册失败不影响应用启动
            val receiver = object : BroadcastReceiver() { // 匿名广播接收器（进程生命周期，不注销）
                override fun onReceive(context: Context?, intent: Intent?) { // 收到广播回调
                    val action = intent?.action ?: return // 取 action，空则返回
                    if (action != Intent.ACTION_SCREEN_ON && action != Intent.ACTION_USER_PRESENT) return // 仅处理亮屏/解锁
                    Logger.d("亮屏看门狗触发器收到广播：$action") // §5.40 E1 插桩：确认接收器是否真的触发
                    appScope.launch { // 异步执行，不阻塞广播分发线程
                        ServiceWatchdog.checkOnce(this@App) // 复用周期看门狗检查（内部自带 3s 宽限与全程兜底）
                    }
                    SkipAccessibilityService.instance?.onScreenWake() // 服务存活时同步重置开屏检测（全进程只注册这一份监听）
                }
            }
            val filter = IntentFilter().apply { // 构造广播过滤器
                addAction(Intent.ACTION_SCREEN_ON) // 屏幕亮起
                addAction(Intent.ACTION_USER_PRESENT) // 用户解锁完成
            }
            if (Build.VERSION.SDK_INT >= 33) { // Android 13+ 必须显式指定接收器导出标志
                registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED) // 系统广播，导出注册
            } else { // 低版本
                @Suppress("DEPRECATION") // 低版本旧签名
                registerReceiver(receiver, filter) // 旧版双参注册
            }
        }.onFailure { Logger.w("注册亮屏看门狗接收器失败", it) } // 失败记录 warn，不影响启动
    }

    /**
     * 播种官方规则源：首次启动时自动添加开发者维护的默认订阅地址并同步一次。
     *
     * 仅在 [OfficialSource.isReady]（地址已配置）且从未播种过时执行；播种后置标记，
     * 用户之后手动删除官方源不会再被自动加回（尊重用户选择）。
     */
    private fun seedOfficialSource() { // 播种官方源方法
        appScope.launch { // 异步执行，不阻塞启动
            runCatching { // 全程兜底，播种失败不影响应用启动
                if (!OfficialSource.isReady) return@launch // 官方地址未配置（占位），跳过
                if (settings.officialSourceSeeded.first()) return@launch // 已播种过，跳过
                val source = subscriptions.add(OfficialSource.NAME, OfficialSource.ADDRESS) // 添加官方源（同 URL 自动去重）
                Logger.i("已播种官方规则源：${OfficialSource.NAME}") // 记录日志
                // 审查 P0-#20：先同步、成功后再落"已播种"标记。原实现先置标记再同步，
                // 一次网络失败就会让官方源永久空转（之后每次启动都判定"已播种"直接跳过）。
                // 注意 syncAndPersist 内部吞异常并返回 success=false，不能只靠"没抛异常"判定。
                val result = SubscriptionSyncer().syncAndPersist(source, subscriptions, repo) // 立即同步一次官方规则
                if (!result.success) { // 同步失败
                    Logger.w("官方规则源首次同步失败（不落播种标记，下次启动重试）：${result.error}")
                    return@launch // 保留"未播种"状态，下次启动重试
                }
                settings.setOfficialSourceSeeded(true) // 同步成功后标记已播种
            }.onFailure { Logger.w("播种官方规则源失败", it) } // 失败记日志
        }
    }

    /**
     * 设置全局未捕获异常处理器。
     *
     * 目的：当无障碍服务所在线程发生未捕获异常时，记录日志并吞掉异常，
     * 避免进程崩溃导致无障碍服务被系统停止。系统重启服务后可继续工作。
     * 仅处理非致命异常；主线程致命异常先同步落盘崩溃堆栈（CrashGuard，供排查 +
     * 下次启动弹窗提示），再交系统默认处理器（避免 ANR）。
     */
    private fun setupCrashHandler() { // 设置全局异常处理器
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler() // 保存系统默认处理器
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable -> // 设置全局处理器
            Logger.e("未捕获异常 [${thread.name}]: ${throwable.message}", throwable) // 记录异常到日志
            // 非主线程异常直接吞掉，让进程继续运行（无障碍服务不中断）
            if (thread != Looper.getMainLooper().thread) { // 非主线程
                // 子线程异常不杀进程，服务可继续工作
            } else { // 主线程异常
                // 先同步落盘崩溃堆栈：既解决"logcat 轮转后异常源无法定位"的排查难题，
                // 又作为下次启动"异常退出"的弹窗标记（见 CrashGuard.consumeCrash）。
                CrashGuard.markCrash(this, throwable) // 同步写崩溃标记
                // 主线程异常仍交系统默认处理器，避免界面卡住导致 ANR
                defaultHandler?.uncaughtException(thread, throwable) // 调用默认处理器
            }
        }
    }

    /** 注册无障碍服务保活 + 跳过事件通知渠道（Android O+ 必需）。 */
    private fun registerNotificationChannels() { // 注册通知渠道方法
        val nm = getSystemService(NotificationManager::class.java) ?: return // 获取通知管理器，失败直接返回
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) { // Android O(8.0) 及以上才需注册渠道
            nm.createNotificationChannel( // 创建服务保活渠道
                NotificationChannel(
                    CHANNEL_SERVICE, // 渠道 ID
                    getString(R.string.notification_channel_service), // 渠道名称（用户可见）
                    NotificationManager.IMPORTANCE_LOW // 低重要性，静默通知
                )
            )
            nm.createNotificationChannel( // 创建跳过事件渠道
                NotificationChannel(
                    CHANNEL_SKIP_EVENT, // 渠道 ID
                    getString(R.string.notification_channel_skip_event), // 渠道名称
                    NotificationManager.IMPORTANCE_DEFAULT // 默认重要性，有声音
                )
            )
            nm.createNotificationChannel( // 创建看门狗渠道（服务掉绑恢复引导，需要用户注意）
                NotificationChannel(
                    CHANNEL_WATCHDOG, // 渠道 ID
                    getString(R.string.notification_channel_watchdog), // 渠道名称
                    NotificationManager.IMPORTANCE_HIGH // 高重要性，有提示音/横幅
                )
            )
        }
    }

    companion object { // 伴生对象，提供静态成员
        const val CHANNEL_SERVICE = "service" // 服务保活通知渠道 ID 常量
        const val CHANNEL_SKIP_EVENT = "skip_event" // 跳过事件通知渠道 ID 常量
        const val CHANNEL_WATCHDOG = "watchdog" // 服务看门狗通知渠道 ID 常量

        @Volatile // 保证多线程可见性
        private var instance: App? = null // 全局单例实例

        /**
         * 获取全局实例。
         *
         * @deprecated 新代码请通过 [AppContainer] 或构造注入获取具体依赖；
         *             仅遗留 UI/服务入口继续使用，避免在数据层扩散隐式单例依赖。
         */
        @Deprecated("请通过构造注入或 AppContainer 获取依赖", ReplaceWith("App.get().container"))
        fun get(): App = instance ?: error("App not yet created") // 获取全局实例，未初始化则抛异常
    }
}
