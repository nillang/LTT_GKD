package com.ltt.gkd.service

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import androidx.core.app.NotificationCompat
import com.ltt.gkd.App
import com.ltt.gkd.R
import com.ltt.gkd.accessibility.WindowEventProcessor
import com.ltt.gkd.action.ActionExecutor
import com.ltt.gkd.gesture.GestureSimulator
import com.ltt.gkd.ocr.OcrManager
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.data.rule.RuleEngine
import com.ltt.gkd.data.rule.RuleMatcher
import com.ltt.gkd.util.ForegroundResolver
import com.ltt.gkd.util.Logger
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
        /** 前台通知文案轮换间隔（毫秒）：30 分钟一条，频率低到无可感知的打扰/耗电（2026-10-15） */
        private const val TEXT_ROTATE_INTERVAL_MS = 30L * 60 * 1000L // 文案轮换间隔
        /** 首次轮换延迟（毫秒）：服务连接后 30 秒即换第一条金句——默认技术文案只在最开头短暂出现（2026-10-15 二改） */
        private const val FIRST_ROTATE_DELAY_MS = 30_000L // 首次轮换延迟
        /**
         * 当前运行中的服务实例引用。
         *
         * 由 [onServiceConnected] 置位、[onUnbind] 置空；用 @Volatile 保证多线程可见性。
         * 外部可通过此字段判断服务是否活跃。
         */
        @Volatile // 保证多线程可见性
        var instance: SkipAccessibilityService? = null // 静态服务实例引用
            private set // 外部只读

        /** enableSelf 能力探测是否已完成（只探测一次，避免每次解绑都反射失败并刷堆栈）。 */
        @Volatile
        private var enableSelfProbed = false // 是否已探测

        /** enableSelf 方法缓存；null 表示当前系统不具备该能力。 */
        @Volatile
        private var enableSelfMethod: java.lang.reflect.Method? = null // 反射方法缓存

        /** 服务连接状态（进程内实时）。 */
        private val _connected = MutableStateFlow(false) // 是否已连接

        /**
         * 服务连接状态流，供 UI 实时刷新"服务运行中"。
         *
         * 实测 vivo 从设置页开启后会经历约 10 秒的"断开→重连"窗口（14:24:18 断开，14:24:28 连上），
         * 而首页只在 ON_RESUME 读一次系统设置，若返回时机落在这个窗口内就会一直显示"未开启"，
         * 直到用户再次切前后台。订阅该流可让连接成功的瞬间立刻纠正 UI。
         */
        val connected: StateFlow<Boolean> = _connected.asStateFlow() // 对外只读状态流

        /**
         * 最近一次成功连接的时刻（elapsedRealtime；0 = 本次进程内从未连接）。
         *
         * vivo 实测：无障碍服务已启用的情况下，系统仍会周期性解绑再重绑（10-20 秒一次，
         * 日志里表现为"已断开 → 10 秒后已连接"）。UI 若严格用 instance != null 判断，
         * 就会在抖动窗口里误报"未连接/正在绑定"。判定"当前是否可用"应结合本字段做宽限。
         */
        @Volatile
        var lastConnectedAt: Long = 0L // 最近连接时刻
            private set

        /**
         * 探测并缓存系统级 enableSelf（API 36+ 的公开方法，compileSdk 35 编译期不可见）。
         *
         * 实测部分 vivo 系统 sdk=37 仍无此方法（NoSuchMethodException 650 次）。
         * 能力探测只做一次：不存在时记一条不带堆栈的 W，之后静默复用 null 结果。
         */
        private fun resolveEnableSelfMethod(): java.lang.reflect.Method? {
            if (enableSelfProbed) return enableSelfMethod // 已探测直接复用
            synchronized(this) { // 双重检查，避免并发解绑重复反射
                if (enableSelfProbed) return enableSelfMethod
                val method = runCatching {
                    SkipAccessibilityService::class.java.getMethod("enableSelf") // 查找公开方法
                }.getOrNull()
                if (method == null) {
                    Logger.w("enableSelf 能力探测失败（当前系统无此方法），改由看门狗告警兜底") // 只记一条
                }
                enableSelfMethod = method // 缓存结果（可能为 null）
                enableSelfProbed = true // 标记已探测
                return method
            }
        }
    }

    // 服务级协程作用域，SupervisorJob 保证子任务异常不会波及兄弟任务。
    // 用 var 而非 val：系统可能复用同一实例重绑（审查 P0-#5），onUnbind 已 cancel 旧作用域，
    // 重连时必须换新，否则所有 stateIn/launch 静默失效——服务"假活"。
    private var scope = newScope() // 服务作用域，Default 调度器

    /** 新建服务作用域（onServiceConnected 发现旧作用域已取消时替换）。 */
    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // 窗口事件处理器：负责将系统事件分发到规则匹配/OCR/手势执行
    private lateinit var processor: WindowEventProcessor // 延迟初始化的事件处理器
    // OCR 管理器，惰性关闭；可能为 null（设备不支持时）
    private var ocr: OcrManager? = null // OCR 管理器引用
    /**
     * 业务组件是否就绪。
     *
     * 不用 `::processor.isInitialized` 判定：系统复用同一实例重绑时 lateinit 仍是 true，
     * 但处理器实际持有的是已取消的作用域（假活）。用显式标志在断开时立即置 false。
     */
    @Volatile private var componentsReady = false // 组件就绪标志
    // contentChanged 事件按包名节流：记录每个包名上次处理 contentChanged 的时间戳，
    // 避免高频内容变化事件（如 systemui）每小时数万次唤醒导致耗电。
    private val contentThrottleAt = ConcurrentHashMap<String, Long>() // 包名 → 上次处理 contentChanged 时间戳
    // §10.6 P2-2：1px 透明悬浮窗保活（TYPE_ACCESSIBILITY_OVERLAY 免权限，GKD 同款双通道之一）
    private var keepAliveOverlayView: android.view.View? = null // 悬浮窗视图引用（解绑时移除）

    /**
     * 服务连接成功时回调。
     *
     * 初始化所有业务组件：构造规则仓库、规则引擎、匹配器、手势执行器、OCR 管理器，
     * 装配到 [WindowEventProcessor]，并异步触发规则加载。
     */
    override fun onServiceConnected() { // 入口：服务连接成功回调
        super.onServiceConnected() // 调用父类初始化
        if (scope.coroutineContext[Job]?.isActive != true) scope = newScope() // P0-#5：旧作用域已取消则换新
        componentsReady = false // 重连期间旧处理器可能持有已取消的作用域，先禁用事件入口
        instance = this // 置位静态实例引用
        lastConnectedAt = android.os.SystemClock.elapsedRealtime() // 记录连接时刻（UI 宽限判定用）
        _connected.value = true // 通知 UI：服务已连接（首页可立即从"未开启"切到"运行中"）
        // 前台服务保活：Android 12+ 要求无障碍服务声明 foregroundServiceType 才能启动前台，
        // 前台服务不会被系统轻易杀掉，配合 Manifest 中的 FOREGROUND_SERVICE_SPECIAL_USE 权限。
        // 2026-11-19 对照实验结论：关掉它并不能阻止 vivo 在敏感界面移除无障碍服务
        // （3 轮设置页测试：2 保留 1 移除，与开启时无显著差异），故保留（进程锚点价值更高）。
        runCatching { startForeground(FOREGROUND_NOTIFY_ID, buildForegroundNotification()) }
            .onFailure { Logger.w("前台服务启动失败（可能未声明权限），不影响跳过功能", it) }
        // 整体包一层 runCatching：任一组件初始化失败（如设备不支持 OCR）时仅记录日志，
        // 不让异常冒泡导致无障碍服务被系统停止。失败时 processor 保持未初始化，
        // onAccessibilityEvent 会因 ::processor.isInitialized 为 false 而安全忽略事件。
        runCatching { initComponents() } // 初始化业务组件
            .onFailure { Logger.e("无障碍服务初始化失败，跳过功能暂不可用", it) } // 失败记录 error 日志
        startForegroundTextRotation() // 前台通知个性化文案轮换（2026-10-15，经典国产动漫金句版）
        // §10.6 P2-2：1px 透明悬浮窗（TYPE_ACCESSIBILITY_OVERLAY 免权限）——
        // 进程持有窗口句柄可显著降低 ColorOS 回收优先级；R-M14 起改为默认关闭，
        // 仅用户在设置页显式开启后才挂载（避免"保活通道互相叠加"）。
        scope.launch {
            val enabled = runCatching { App.get().settings.keepAliveOverlayEnabled.first() }.getOrDefault(false)
            if (KeepAlivePolicy.overlayEnabled(enabled)) {
                keepAliveOverlayView = KeepAliveOverlay.attach( // 挂载悬浮窗
                    this@SkipAccessibilityService, // 无障碍服务上下文（此类型窗口仅服务上下文可添加）
                    android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY // 无障碍覆盖层类型
                )
            }
        }
        ServiceWatchdog.cancelQuickCheck(this) // §5.40 E1：服务已连上，取消待执行的掉绑快速复核（避免无谓唤醒）
    }

    /**
     * 亮屏/解锁时重置开屏检测。
     *
     * 接收器统一由 [App] 的进程级注册处持有（同一进程只注册一份 SCREEN_ON/USER_PRESENT 监听），
     * 这里只暴露服务侧处理入口；服务未连接时调用是安全的空操作。
     */
    internal fun onScreenWake() {
        if (!componentsReady) return // 处理器未就绪则跳过
        scope.launch { // 异步重置，避免阻塞广播分发线程
            runCatching { processor.onScreenOn() }
                .onFailure { Logger.d("屏幕亮起重置开屏检测失败", it) }
        }
    }

    /**
     * 内存压力回调（§5.63）。
     *
     * 实测进程 PSS 165MB / SwapPss 99MB，11-15 曾因 LOW_MEMORY 被系统击杀。
     * ML Kit 识别器常驻是主要可回收项：收到内存压力即提前 close，下次 OCR 按需重建，
     * 用几百毫秒的重建代价换进程存活（跳广告服务活着比单次 OCR 快更重要）。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) { // 运行中低内存及更严重的等级
            ocr?.releaseIdleRecognizer("onTrimMemory=$level") // 提前释放识别器
        }
    }

    /**
     * 构建前台常驻通知。
     *
     * 使用 [App.CHANNEL_SERVICE]（跳过服务通知渠道，低重要性），
     * 保证用户能看到小狐在运行但不会被频繁打扰。
     *
     * 2026-10-15 三改：不再显示"小狐运行中"标题行——金句直接作为通知主显示，
     * 与李跳跳"派大星…"式单行表达一致；正文行留空（系统小图标 + 渠道名仍由系统渲染）。
     *
     * @param quote 金句文案（作为通知标题显示）；默认随机抽一条金句，轮换时传入指定金句
     */
    private fun buildForegroundNotification(
        quote: String = randomQuote() // 默认随机一条金句（服务首次前台化即显示金句，不再出现技术文案）
    ) = // 构建前台通知
        NotificationCompat.Builder(this, App.CHANNEL_SERVICE) // 使用跳过服务通知渠道
            .setContentTitle(quote) // 标题：直接显示金句（不再显示"小狐运行中"）
            .setSmallIcon(android.R.drawable.ic_menu_compass) // 小图标（系统内置指南针，简洁）
            .setOngoing(true) // 常驻通知，用户无法手动划掉
            .setPriority(NotificationCompat.PRIORITY_LOW) // 低重要性，静默不打扰
            .build() // 构建完成

    /**
     * 从金句文案池随机抽一条（2026-10-15 三改抽取逻辑下沉为公共方法）。
     *
     * @return 随机一条金句；文案池为空或读取异常时回退默认技术文案（永不返回空串）
     */
    private fun randomQuote(): String { // 随机抽取金句
        val texts = runCatching { resources.getStringArray(R.array.foreground_text_variants) } // 读金句池
            .getOrDefault(emptyArray()) // 异常回退空池
        if (texts.isEmpty()) return getString(R.string.notification_foreground_text) // 空池回退默认技术文案（防御）
        return texts[kotlin.random.Random.nextInt(texts.size)] // 随机一条
    }

    /**
     * 前台通知个性化文案轮换（2026-10-15 二改：经典国产动漫金句版）。
     *
     * 动机：常驻通知正文"广告自动跳过服务正在监听应用窗口"技术感太重，
     * 改用经典国产动漫金句文案池（strings.xml foreground_text_variants，
     * 1990–2010 年间的 10 句：海尔兄弟/西游记/哪吒传奇/喜羊羊等）每 30 分钟随机轮换一条，
     * 传达同样的"服务在运行"语义但更有情怀。
     *
     * 实现说明：
     * - startForeground(同 ID) 复用原通知槽位刷新正文，不会产生新通知；
     * - 轮换协程挂在服务作用域 scope 上，服务销毁时随 scope.cancel 自动终止；
     * - 全程 runCatching：文案刷新失败只记日志，绝不影响跳过主链路。
     */
    private fun startForegroundTextRotation() { // 文案轮换入口
        scope.launch { // 轮换协程（服务销毁时随作用域取消自动结束）
            val texts = runCatching { resources.getStringArray(R.array.foreground_text_variants) } // 读个性化文案池
                .getOrDefault(emptyArray()) // 资源读取异常回退空池（防御，不崩服务）
            if (texts.isEmpty()) return@launch // 空池直接不轮换（保持默认文案）
            var lastIdx = -1 // 上一条下标（避免连续两条重复）
            var interval = FIRST_ROTATE_DELAY_MS // 首次 30 秒即换（2026-10-15 二改），后续走 30 分钟间隔
            while (true) { // 常驻轮换循环
                delay(interval) // 等待到下一个轮换点
                interval = TEXT_ROTATE_INTERVAL_MS // 首次之后固定 30 分钟
                var idx = kotlin.random.Random.nextInt(texts.size) // 随机抽取一条
                if (texts.size > 1) { // 池子大于 1 才有去重意义
                    while (idx == lastIdx) idx = kotlin.random.Random.nextInt(texts.size) // 抽到与上一条重复就重抽
                }
                lastIdx = idx // 记录本次下标
                runCatching { // 刷新护栏
                    startForeground(FOREGROUND_NOTIFY_ID, buildForegroundNotification(texts[idx])) // 同 ID 重入前台：仅刷新正文
                }.onFailure { Logger.d("前台通知文案轮换失败", it) } // 失败仅记日志，不影响主链路
            }
        }
    }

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
            try { // P0-#3：SupervisorJob 不吞异常，reload 抛错会崩进程
                repo.reload() // 异步加载本地 + 订阅的规则
                Logger.i("无障碍服务已连接，规则就绪") // 记录日志
            } catch (ce: CancellationException) { // 服务重绑时作用域取消
                throw ce // 保留取消语义
            } catch (t: Throwable) { // 其它异常
                Logger.w("规则加载失败（服务继续运行，等待下次重载）", t) // 记录 warn 不崩
            }
        }
        componentsReady = true // 装配完成，开始接收事件
    }

    /**
     * 系统无障碍事件回调。
     *
     * 收到事件后转交 [processor] 异步处理；空事件或处理器未初始化时直接忽略。
     *
     * @param event 系统无障碍事件，可能为 null
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { // 入口：事件回调
        if (event == null || !componentsReady) return // 空事件或处理器未就绪直接返回
        // 同步取出所需字段：AccessibilityEvent 在回调返回后会被系统回收/复用，
        // 不能在异步协程里再访问它，否则可能读到脏数据或抛异常。
        val type = event.eventType // 同步取事件类型快照
        val pkg = event.packageName?.toString() ?: return // 同步取包名快照，无包名忽略
        val cls = event.className?.toString() // 同步取类名快照
        when (type) { // 按事件类型差异化处理（参考 GKD 扫描间隔，省电关键）
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> { // 窗口切换/弹窗：关键信号，立即处理不延迟
                // 方案 A 降级信号：记录最后前台包名。服务被系统移除后收不到任何事件，
                // A11yFixer 在无"使用情况访问"权限时只能靠这份 60 秒内新鲜的缓存判定前台。
                com.ltt.gkd.util.ForegroundResolver.recordWindowForeground(pkg)
                handleEvent(pkg, cls, fromWindowState = true) // 立即异步处理（窗口切换标记：§5.41 空闲重入判定）
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> { // 内容变化：高频事件，按包名节流
                val now = System.currentTimeMillis() // 当前时间戳
                // 新引擎：开屏窗口内不节流——调度器以 120ms 间隔合并请求，按钮出现的那个事件不能被吞掉
                val splash = com.ltt.gkd.accessibility.SplashSession.shared
                val inSplash = com.ltt.gkd.accessibility.scan.SkipEngineFlags.newEngine &&
                    splash.currentPkg == pkg && splash.inWindow(now)
                if (!inSplash && now - (contentThrottleAt[pkg] ?: 0L) < CONTENT_THROTTLE_MS) { // 节流窗口内，忽略本次
                    // 开屏计时追蹤：窗口内被节流丢掉的内容变化也记下（判断按钮出现的事件是否被吞）
                    val s = com.ltt.gkd.accessibility.SplashSession.shared
                    if (s.currentPkg == pkg && s.inWindow(now)) {
                        Logger.i("event=splash_scan pkg=$pkg dt=${now - s.foregroundAt} trig=content took=0 result=dropped_throttle")
                    }
                    return
                }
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
        componentsReady = false // 先关事件入口：旧处理器随作用域一起作废
        // 只清理"自己"的静态引用：系统重建服务时可能先连上新实例、再回调旧实例的 onUnbind，
        // 无条件置空会抹掉新实例引用，导致 UI（保活体检等）长期误判"未连接"（2026-11-19 实证）
        if (instance === this) instance = null // 只清自己的引用
        if (instance == null) _connected.value = false // 通知 UI 重新以系统设置判断状态（新实例在场则保持 true）
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) } // 清理前台通知
        runCatching { ocr?.close() } // 关闭 OCR 资源，忽略异常
        KeepAliveOverlay.remove(this, keepAliveOverlayView) // §10.6 P2-2：移除 1px 悬浮窗（避免窗口泄漏）
        keepAliveOverlayView = null // 清空引用
        scope.cancel() // 取消服务作用域内所有协程
        // 2026-11-30：断开时记录前台包名——诊断包显示 430/588 次断开发生在敏感清单之外，
        // 用真实分布补全 ProtectedScenes，减少"写回 → 再被 i管家移除"的无效拉锯。
        // 保留"无障碍服务已断开"前缀，诊断统计按此文本计数。
        val fgPkg = runCatching { ForegroundResolver.lastForeground(this) }.getOrNull() // 失败按未知
        Logger.i("无障碍服务已断开 fg=${fgPkg ?: "unknown"}") // 记录日志
        // 跨品牌自动学习（2026-12-04）：须在立即修复写回之前读启用列表，才能判断是否"被移除"
        runCatching { LearnedScenes.onDisconnected(this, fgPkg) }.onFailure { Logger.w("场景学习失败", it) }
        FreezeProbe.start(this) // 空窗期打点：解冻后能发现"被冻结过"（vivo 未允许后台高耗电）
        // 零延迟自愈：onUnbind 是唯一"当场知道"的掉绑信号，此时进程存活、特权通道可用。
        // 诊断包实证：写入 Secure 设置后系统 13~47ms 即重绑，而原路径最短也要等 8 秒轮询。
        // 路径 B（移除→加回）自己造成的断开必须跳过，否则会与 500ms 后的加回互相踩踏。
        if (!A11yFixer.isRebindInProgress()) { // 非自家动作造成的断开
            ServiceWatchdog.requestImmediateFix(this) // 立即在进程级作用域尝试修复
        }
        // §5.40 E1：掉绑后排程 30 秒快速复核——ColorOS 会杀缓存进程使动态广播接收器失效，
        // WorkManager 任务可在进程死亡后重新拉起进程执行，是国产 ROM 上唯一可靠的延迟触发通道。
        ServiceWatchdog.scheduleQuickCheck(this) // 排程掉绑快速复核（服务重连时自动取消）
        // §10.6 P0-2：掉绑后立即拉起保活服务前台化进程——对抗 ColorOS"掉绑后几十秒杀缓存进程"
        // （本服务 stopForeground 后进程失去前台地位，KeepAliveService 顶上保住进程，
        // 使 30 秒快速复核、通知监听 requestRebind 自救有执行环境；无障碍恢复后自动退场）。
        runCatching { // 拉起护栏
            val svc = Intent(this, KeepAliveService::class.java) // 构造保活服务意图
            if (Build.VERSION.SDK_INT >= 26) { // Android 8+ 前台服务启动方式
                startForegroundService(svc) // 前台启动（服务内自行 startForeground）
            } else { // 低版本
                startService(svc) // 普通启动
            }
        }.onFailure { Logger.d("掉绑后拉起保活服务失败（可能受 FGS 后台启动限制），依赖 WorkManager 兜底", it) } // 失败仅记 debug
        // R-M14（决策 6）：不再在 onUnbind 里自动 startActivity 把用户拉回应用——
        // Android 10+ 后台启动 Activity 受限，且用户明确反感被弹回；恢复入口改为
        // 高优先级告警通知（含"立即重绑"动作）与快捷磁贴。
        // §5.59 P0-1：系统级重开弹窗——服务被系统解绑（进程仍存活）时，系统直接弹
        // "重新开启"确认框，用户点一下即恢复，免进设置拨开关。
        // enableSelf 是 API 36（Android 16）才加入的公开方法，compileSdk 35 编译期不可见，
        // 用一次性能力探测 + 缓存替代每次解绑的反射尝试（实测部分 sdk=37 机型根本没有此方法，
        // 旧实现每次解绑都抛 NoSuchMethodException，5 天 650 条带堆栈日志）。
        if (Build.VERSION.SDK_INT >= 36) { // API 36+ 才可能具备
            resolveEnableSelfMethod()?.let { method -> // 探测一次并缓存（null 则静默跳过）
                runCatching { method.invoke(this) } // 请求系统弹重开确认框（不适用时系统静默忽略）
                    .onFailure { Logger.w("enableSelf 调用失败，依赖看门狗告警兜底") } // 不带堆栈，避免刷屏
            }
        }
        return super.onUnbind(intent) // 调用父类返回结果（传入原始 intent 参数）
    }
}
