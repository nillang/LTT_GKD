package com.ltt.gkd.service // 包声明：本文件属于服务包 com.ltt.gkd.service

import android.accessibilityservice.AccessibilityService // 导入 AccessibilityService，无障碍服务基类
import android.content.BroadcastReceiver // 导入 BroadcastReceiver，监听屏幕亮灭/解锁广播
import android.content.Context // 导入 Context，注册广播接收器
import android.content.Intent // 导入 Intent，用于 onUnbind 参数
import android.content.IntentFilter // 导入 IntentFilter，构造广播过滤器
import android.os.Build // 导入 Build，动态注册广播的版本判断
import android.view.accessibility.AccessibilityEvent // 导入 AccessibilityEvent，系统无障碍事件
import androidx.core.app.NotificationCompat // 导入 NotificationCompat，构建前台通知
import com.ltt.gkd.App // 导入 App，获取全局应用实例
import com.ltt.gkd.R // 导入 R，前台通知文案资源
import com.ltt.gkd.accessibility.WindowEventProcessor // 导入 WindowEventProcessor，窗口事件处理器
import com.ltt.gkd.action.ActionExecutor // 导入 ActionExecutor，动作执行器
import com.ltt.gkd.gesture.GestureSimulator // 导入 GestureSimulator，手势模拟器
import com.ltt.gkd.ocr.OcrManager // 导入 OcrManager，OCR 管理器
import com.ltt.gkd.data.prefs.SettingsStore // 导入 SettingsStore，设置存储
import com.ltt.gkd.data.rule.RuleEngine // 导入 RuleEngine，规则引擎
import com.ltt.gkd.data.rule.RuleMatcher // 导入 RuleMatcher，规则匹配器
import com.ltt.gkd.util.Logger // 导入 Logger，日志工具
import java.util.concurrent.ConcurrentHashMap // 导入 ConcurrentHashMap，contentChanged 事件按包名节流
import kotlinx.coroutines.CancellationException // 导入 CancellationException，区分正常取消与真异常
import kotlinx.coroutines.CoroutineScope // 导入 CoroutineScope，协程作用域
import kotlinx.coroutines.Dispatchers // 导入 Dispatchers，调度器
import kotlinx.coroutines.SupervisorJob // 导入 SupervisorJob，子任务异常隔离
import kotlinx.coroutines.cancel // 导入 cancel，取消作用域
import kotlinx.coroutines.flow.SharingStarted // 导入 SharingStarted，Flow 共享启动策略
import kotlinx.coroutines.flow.combine // 导入 combine，合并 Flow
import kotlinx.coroutines.flow.stateIn // 导入 stateIn，将 Flow 转为 StateFlow
import kotlinx.coroutines.launch // 导入 launch，启动协程

/**
 * 核心无障碍服务。
 *
 * - 接收系统事件 → 委托 [processor] 处理
 * - 服务自身的生命周期管理：连接时初始化组件，断开时清理
 * - 业务逻辑（规则匹配/OCR/手势）位于 [com.ltt.gkd.accessibility]、[com.ltt.gkd.action]、[com.ltt.gkd.gesture]、[com.ltt.gkd.ocr] 包
 */
class SkipAccessibilityService : AccessibilityService() { // 继承 AccessibilityService 实现

    companion object { // 伴生对象：持有静态 instance 引用
        /** 前台常驻通知 ID（startForeground 使用，需固定避免通知堆积） */
        private const val FOREGROUND_NOTIFY_ID = 1001 // 固定通知 ID
        /** contentChanged 事件节流间隔（毫秒）：同一包名在该窗口内最多处理一次，参考 GKD 扫描间隔 */
        private const val CONTENT_THROTTLE_MS = 300L // contentChanged 节流间隔
        /**
         * 当前运行中的服务实例引用。
         *
         * 由 [onServiceConnected] 置位、[onUnbind] 置空；用 @Volatile 保证多线程可见性。
         * 外部可通过此字段判断服务是否活跃。
         */
        @Volatile // 保证多线程可见性
        var instance: SkipAccessibilityService? = null // 静态服务实例引用
            private set // 外部只读
    }

    // 服务级协程作用域，SupervisorJob 保证子任务异常不会波及兄弟任务
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default) // 服务作用域，Default 调度器
    // 窗口事件处理器：负责将系统事件分发到规则匹配/OCR/手势执行
    private lateinit var processor: WindowEventProcessor // 延迟初始化的事件处理器
    // OCR 管理器，惰性关闭；可能为 null（设备不支持时）
    private var ocr: OcrManager? = null // OCR 管理器引用
    // contentChanged 事件按包名节流：记录每个包名上次处理 contentChanged 的时间戳，
    // 避免高频内容变化事件（如 systemui）每小时数万次唤醒导致耗电。
    private val contentThrottleAt = ConcurrentHashMap<String, Long>() // 包名 → 上次处理 contentChanged 时间戳
    // 屏幕亮起/解锁广播接收器：息屏解锁后重置开屏检测（见 §5.34，防应用重新弹开屏广告被误放）
    private var screenReceiver: BroadcastReceiver? = null // 屏幕状态广播接收器引用

    /**
     * 服务连接成功时回调。
     *
     * 初始化所有业务组件：构造规则仓库、规则引擎、匹配器、手势执行器、OCR 管理器，
     * 装配到 [WindowEventProcessor]，并异步触发规则加载。
     */
    override fun onServiceConnected() { // 入口：服务连接成功回调
        super.onServiceConnected() // 调用父类初始化
        instance = this // 置位静态实例引用
        // 启动前台服务保活：Android 12+ 要求无障碍服务声明 foregroundServiceType 才能启动前台，
        // 前台服务不会被系统轻易杀掉（即使 ColorOS/OPPO 等国产 ROM 也会优先保留），
        // 配合 Manifest 中的 FOREGROUND_SERVICE_SPECIAL_USE 权限。
        runCatching { startForeground(FOREGROUND_NOTIFY_ID, buildForegroundNotification()) }
            .onFailure { Logger.w("前台服务启动失败（可能未声明权限），不影响跳过功能", it) }
        // 整体包一层 runCatching：任一组件初始化失败（如设备不支持 OCR）时仅记录日志，
        // 不让异常冒泡导致无障碍服务被系统停止。失败时 processor 保持未初始化，
        // onAccessibilityEvent 会因 ::processor.isInitialized 为 false 而安全忽略事件。
        runCatching { initComponents() } // 初始化业务组件
            .onFailure { Logger.e("无障碍服务初始化失败，跳过功能暂不可用", it) } // 失败记录 error 日志
        registerScreenReceiver() // 注册屏幕亮起/解锁广播（息屏解锁后重新检测开屏广告）
        ServiceWatchdog.cancelQuickCheck(this) // §5.40 E1：服务已连上，取消待执行的掉绑快速复核（避免无谓唤醒）
    }

    /**
     * 动态注册屏幕亮起/解锁广播接收器。
     *
     * Android 8+ 系统广播（SCREEN_ON / USER_PRESENT）必须在运行时动态注册；
     * Android 13+ 还要求显式指定 RECEIVER_EXPORTED（广播来自系统）。
     */
    private fun registerScreenReceiver() { // 注册屏幕状态广播
        if (screenReceiver != null) return // 已注册则跳过
        val receiver = object : BroadcastReceiver() { // 匿名广播接收器
            override fun onReceive(context: Context?, intent: Intent?) { // 收到广播回调
                val action = intent?.action ?: return // 取 action，空则返回
                if (action != Intent.ACTION_SCREEN_ON && action != Intent.ACTION_USER_PRESENT) return // 仅处理亮屏/解锁
                if (!::processor.isInitialized) return // 处理器未就绪则跳过
                scope.launch { // 异步重置，避免阻塞广播主线程
                    runCatching { processor.onScreenOn() } // 重置开屏检测
                        .onFailure { Logger.d("屏幕亮起重置开屏检测失败", it) } // 失败记录 debug
                }
            }
        }
        val filter = IntentFilter().apply { // 构造过滤器
            addAction(Intent.ACTION_SCREEN_ON) // 亮屏（可能未解锁）
            addAction(Intent.ACTION_USER_PRESENT) // 用户解锁完成
        }
        runCatching { // 动态注册，版本兼容
            if (Build.VERSION.SDK_INT >= 33) { // Android 13+（targetSdk 34 强制要求）
                registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED) // 显式 EXPORTED（广播来自系统）
            } else { // 低版本
                @Suppress("DEPRECATION") // 低版本旧签名
                registerReceiver(receiver, filter) // 旧版双参注册
            }
        }.onFailure { Logger.w("注册屏幕广播失败", it) } // 失败记录 warn
        screenReceiver = receiver // 保存引用，供注销
    }

    /** 注销屏幕广播接收器（服务解绑时调用，避免泄漏）。 */
    private fun unregisterScreenReceiver() { // 注销屏幕状态广播
        val receiver = screenReceiver ?: return // 无接收器则跳过
        runCatching { unregisterReceiver(receiver) } // 注销，忽略异常
            .onFailure { Logger.d("注销屏幕广播失败", it) } // 失败记录 debug
        screenReceiver = null // 清空引用
    }

    /**
     * 构建前台常驻通知。
     *
     * 使用 [App.CHANNEL_SERVICE]（跳过服务通知渠道，低重要性），
     * 保证用户能看到小狐在运行但不会被频繁打扰。
     */
    private fun buildForegroundNotification() = // 构建前台通知
        NotificationCompat.Builder(this, App.CHANNEL_SERVICE) // 使用跳过服务通知渠道
            .setContentTitle(getString(R.string.notification_foreground_title)) // 标题：小狐运行中
            .setContentText(getString(R.string.notification_foreground_text)) // 正文：正在监听应用窗口
            .setSmallIcon(android.R.drawable.ic_menu_compass) // 小图标（系统内置指南针，简洁）
            .setOngoing(true) // 常驻通知，用户无法手动划掉
            .setPriority(NotificationCompat.PRIORITY_LOW) // 低重要性，静默不打扰
            .build() // 构建完成

    /**
     * 初始化所有业务组件：构造规则仓库、规则引擎、匹配器、手势执行器、OCR 管理器，
     * 装配到 [WindowEventProcessor]，并异步触发规则加载。
     *
     * 抽成独立方法便于 [onServiceConnected] 用 runCatching 统一兜底。
     */
    private fun initComponents() { // 内部：装配业务组件
        val app = App.get() // 获取全局 App 实例
        val settings: SettingsStore = app.settings // 取出设置存储
        val repo = app.repo // 使用全局共享规则仓库（与界面/后台 Worker 同一实例）
        // 规则源 = 仓库规则 - 用户手动禁用的规则
        val rulesSource = combine(repo.rules, settings.disabledRuleIds) { rules, disabledIds -> // 合并规则流与禁用列表
            if (disabledIds.isEmpty()) rules else rules.filter { it.id !in disabledIds } // 禁用列表空则原样，否则过滤
        }.stateIn(scope, SharingStarted.Eagerly, emptyList()) // 转 StateFlow，Eagerly 立即启动
        val engine = RuleEngine(rulesSource) // 构造规则引擎
        val matcher = RuleMatcher() // 构造规则匹配器
        val gesture = GestureSimulator(this) // 构造手势模拟器
        val executor = ActionExecutor(this, gesture) // 构造动作执行器
        val ocrManager = OcrManager(this, gesture) // 构造 OCR 管理器
        ocr = ocrManager // 保存到字段
        val whitelist = app.whitelist // 取出白名单存储

        processor = WindowEventProcessor( // 装配事件处理器
            service = this, // 服务实例
            repo = repo, // 规则仓库
            engine = engine, // 规则引擎
            matcher = matcher, // 匹配器
            executor = executor, // 动作执行器
            ocr = ocrManager, // OCR 管理器
            settings = settings, // 设置
            whitelist = whitelist, // 白名单
            history = app.history, // 跳过历史
            launchStore = app.launchHistory, // 应用打开记录
            scope = scope // 传入服务作用域：事件处理器用它常驻缓存设置快照
        )
        scope.launch { // 启动后台协程加载规则
            repo.reload() // 异步加载本地 + 订阅的规则
            Logger.i("无障碍服务已连接，规则就绪") // 记录日志
        }
    }

    /**
     * 系统无障碍事件回调。
     *
     * 收到事件后转交 [processor] 异步处理；空事件或处理器未初始化时直接忽略。
     *
     * @param event 系统无障碍事件，可能为 null
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { // 入口：事件回调
        if (event == null || !::processor.isInitialized) return // 空事件或处理器未就绪直接返回
        // 同步取出所需字段：AccessibilityEvent 在回调返回后会被系统回收/复用，
        // 不能在异步协程里再访问它，否则可能读到脏数据或抛异常。
        val type = event.eventType // 同步取事件类型快照
        val pkg = event.packageName?.toString() ?: return // 同步取包名快照，无包名忽略
        val cls = event.className?.toString() // 同步取类名快照
        when (type) { // 按事件类型差异化处理（参考 GKD 扫描间隔，省电关键）
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> { // 窗口切换/弹窗：关键信号，立即处理不延迟
                handleEvent(pkg, cls, fromWindowState = true) // 立即异步处理（窗口切换标记：§5.41 空闲重入判定）
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> { // 内容变化：高频事件，按包名节流
                val now = System.currentTimeMillis() // 当前时间戳
                if (now - (contentThrottleAt[pkg] ?: 0L) < CONTENT_THROTTLE_MS) return // 节流窗口内，忽略本次
                contentThrottleAt[pkg] = now // 更新该包名上次处理时间
                handleEvent(pkg, cls, fromWindowState = false) // 异步处理（内容变化不触发空闲重入）
            }
            // 其它事件类型（点击/触摸/通知等）不参与广告匹配，直接忽略以减少无谓唤醒
        }
    }

    /**
     * 内部：将事件快照交给处理器异步处理，异常兜底不干扰后续事件。
     *
     * @param pkg 事件包名快照
     * @param cls 事件类名快照
     * @param fromWindowState 是否由 TYPE_WINDOW_STATE_CHANGED 触发（§5.41 空闲重入只信任窗口切换事件）
     */
    private fun handleEvent(pkg: String, cls: String?, fromWindowState: Boolean) { // 内部：异步处理事件
        scope.launch { // 在服务作用域中异步处理
            try { // 兜底捕获处理异常
                processor.handle(pkg, cls, fromWindowState) // 传入快照处理
            } catch (ce: CancellationException) { // 协程取消（如服务重绑时 scope.cancel）
                throw ce // 属正常取消，向上重抛，不记为错误、不吞掉取消语义
            } catch (t: Throwable) { // 其它异常
                Logger.w("处理无障碍事件异常", t) // 记录 warn，不影响后续事件处理
            }
        }
    }

    /**
     * 服务被系统中断时回调（如反馈服务冲突）。
     */
    override fun onInterrupt() { // 入口：系统中断回调
        Logger.w("无障碍服务被中断") // 记录 warn 日志
    }

    /**
     * 服务解绑时回调：清理 [instance] 引用、关闭 OCR、取消协程作用域。
     *
     * 若为系统异常断开（非用户主动关闭），尝试延迟重启服务。
     *
     * @param intent 触发解绑的 Intent
     * @return 是否调用父类解绑逻辑
     */
    override fun onUnbind(intent: Intent?): Boolean { // 入口：解绑回调
        instance = null // 清空静态引用
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) } // 清理前台通知
        runCatching { ocr?.close() } // 关闭 OCR 资源，忽略异常
        unregisterScreenReceiver() // 注销屏幕广播接收器，避免泄漏
        scope.cancel() // 取消服务作用域内所有协程
        Logger.i("无障碍服务已断开") // 记录日志
        // §5.40 E1：掉绑后排程 30 秒快速复核——ColorOS 会杀缓存进程使动态广播接收器失效，
        // WorkManager 任务可在进程死亡后重新拉起进程执行，是国产 ROM 上唯一可靠的延迟触发通道。
        ServiceWatchdog.scheduleQuickCheck(this) // 排程掉绑快速复核（服务重连时自动取消）
        // 仅当系统设置中无障碍开关仍处于开启状态（说明是崩溃/异常断开而非用户主动关闭）时，
        // 才尝试唤起进程，配合系统对已启用无障碍服务的自动重启机制恢复。
        // 用户主动关闭时开关已从系统设置移除，此处不再弹出主界面打扰用户。
        if (isServiceStillEnabledInSettings()) { // 仍启用 = 异常断开
            runCatching { // 尝试唤起进程
                val launchIntent = packageManager.getLaunchIntentForPackage(packageName) // 获取启动 Intent
                launchIntent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) // 新任务栈
                if (launchIntent != null) startActivity(launchIntent) // 启动主 Activity 唤起进程
            }.onFailure { Logger.w("异常断开后唤起进程失败", it) } // 失败记录 warn
        }
        return super.onUnbind(intent) // 调用父类返回结果（传入原始 intent 参数）
    }

    /**
     * 判断系统设置中本无障碍服务是否仍处于"已启用"状态。
     *
     * 用于区分"用户主动关闭"与"异常断开"：主动关闭时系统会先把本服务从
     * [android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES] 中移除再回调解绑，
     * 此时返回 false；异常断开时开关仍在，返回 true。读取失败时保守返回 false（不打扰用户）。
     */
    private fun isServiceStillEnabledInSettings(): Boolean = runCatching { // 读取系统无障碍开关状态
        val enabled = android.provider.Settings.Secure.getString( // 读取安全设置字符串
            contentResolver, // 内容解析器
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES // 已启用无障碍服务键
        ) ?: "" // 为空时用空串
        enabled.contains("$packageName/") // 含本应用组件前缀即视为仍启用
    }.getOrDefault(false) // 读取异常时保守返回 false
}
