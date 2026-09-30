package com.ltt.gkd.accessibility // 包声明：本文件属于无障碍处理包 com.ltt.gkd.accessibility

import android.accessibilityservice.AccessibilityService // 导入 AccessibilityService，作为 service 字段类型
import android.view.accessibility.AccessibilityNodeInfo // 导入 AccessibilityNodeInfo，无障碍节点
import com.ltt.gkd.action.ActionExecutor // 导入 ActionExecutor，动作执行器
import com.ltt.gkd.data.app.WhitelistStore // 导入 WhitelistStore，白名单存储
import com.ltt.gkd.data.history.SkipHistoryStore // 导入 SkipHistoryStore，跳过历史
import com.ltt.gkd.data.launch.AppLaunchStore // 导入 AppLaunchStore，应用打开记录
import com.ltt.gkd.data.prefs.SettingsStore // 导入 SettingsStore，设置存储
import com.ltt.gkd.ocr.OcrAttempt // 导入 OcrAttempt，OCR 尝试结果密封类
import com.ltt.gkd.ocr.OcrManager // 导入 OcrManager，OCR 管理器
import com.ltt.gkd.data.rule.ActionType // 导入 ActionType，动作类型枚举
import com.ltt.gkd.data.rule.MatchType // 导入 MatchType，匹配类型枚举（含 OCR）
import com.ltt.gkd.data.rule.Rule // 导入 Rule，规则数据类
import com.ltt.gkd.data.rule.RuleEngine // 导入 RuleEngine，规则引擎
import com.ltt.gkd.data.rule.RuleMatcher // 导入 RuleMatcher，规则匹配器
import com.ltt.gkd.data.rule.RuleRepository // 导入 RuleRepository，规则仓库
import com.ltt.gkd.util.Logger // 导入 Logger，日志
import com.ltt.gkd.util.NodeUtils // 导入 NodeUtils，节点工具
import kotlinx.coroutines.CancellationException // 导入 CancellationException，复扫协程取消语义（§5.37）
import kotlinx.coroutines.CoroutineScope // 导入 CoroutineScope，常驻收集设置 Flow 用
import kotlinx.coroutines.delay // 导入 delay，窗口错位时的延迟重试
import kotlinx.coroutines.flow.SharingStarted // 导入 SharingStarted，StateFlow 共享策略
import kotlinx.coroutines.flow.StateFlow // 导入 StateFlow，设置快照类型
import kotlinx.coroutines.flow.stateIn // 导入 stateIn，把 Flow 转常驻 StateFlow
import kotlinx.coroutines.launch // 导入 launch，启动开屏复扫协程（§5.37）
import kotlinx.coroutines.sync.Mutex // 导入 Mutex，事件串行化
import kotlinx.coroutines.sync.withLock // 导入 withLock，加锁执行
import java.util.concurrent.ConcurrentHashMap // 导入 ConcurrentHashMap，线程安全缓存
import java.util.concurrent.atomic.AtomicBoolean // 导入 AtomicBoolean，开屏复扫防重入标记（§5.37）

/**
 * 窗口事件处理器。
 *
 * 处理流程：
 * 1. 解析事件来源包名与 Activity
 * 2. 从 [RuleEngine] 获取候选规则
 * 3. 对每条规则用 [RuleMatcher] 在控件树中查找命中节点
 * 4. 命中则委托 [ActionExecutor] 执行动作，并标记节流
 * 5. 若所有节点匹配规则未命中但开启了 OCR，触发 [OcrManager] 兜底
 */
class WindowEventProcessor(
    private val service: AccessibilityService, // 无障碍服务，提供 rootInActiveWindow 等
    private val repo: RuleRepository, // 规则仓库
    private val engine: RuleEngine, // 规则引擎，提供候选与节流
    private val matcher: RuleMatcher, // 规则匹配器
    private val executor: ActionExecutor, // 动作执行器
    private val ocr: OcrManager, // OCR 管理器
    private val settings: SettingsStore, // 用户设置
    private val whitelist: WhitelistStore, // 应用白名单
    private val history: SkipHistoryStore, // 跳过历史
    private val launchStore: AppLaunchStore, // 应用打开记录
    private val scope: CoroutineScope // 服务协程作用域：设置快照收集 + 开屏复扫排程（§5.37 需在方法内使用故提升为属性）
) {

    // 设置快照：把 DataStore Flow 以 Eagerly 常驻收集为 StateFlow，事件处理直接读内存 value。
    // 此前 processEvent 在事件锁内对 settings.ocrEnabled / skipNotificationEnabled 调 first()，
    // 每次都可能触发 DataStore 读取（首次为磁盘 I/O），白白占用 6s 开屏窗口的响应时间。
    // 初始值与 DataStore 默认值一致（OCR 开/通知关），收集到位前的短暂窗口内行为等同默认值，安全。
    private val ocrEnabledFlow: StateFlow<Boolean> = settings.ocrEnabled // OCR 开关快照
        .stateIn(scope, SharingStarted.Eagerly, true) // 常驻收集，读内存零 I/O
    private val skipNotiEnabledFlow: StateFlow<Boolean> = settings.skipNotificationEnabled // 跳过通知开关快照
        .stateIn(scope, SharingStarted.Eagerly, false) // 常驻收集，读内存零 I/O

    private val lock = Mutex() // 串行化事件处理，避免并发触发误点
    @Volatile // 保证多线程可见性
    private var lastPkg: String? = null // 上次事件包名，用于检测应用切换
    @Volatile // 保证多线程可见性
    private var pkgForegroundAt = 0L // 当前应用切到前台的时间戳，用于界定"开屏窗口"
    @Volatile // 保证多线程可见性
    private var skippedThisLaunch = false // 本次进入该应用是否已成功跳过（跳过后即关闭通用兜底，避免误点首页）
    @Volatile // 保证多线程可见性
    private var currentLaunchCold = true // 本次进入该应用是否为冷启动（§5.38 B2：热启动拉长 OCR 节流）

    /** 静默路径采样时间表：包名 → 上次采样日志时间（§5.40 C2）。 */
    private val silentLogAt = ConcurrentHashMap<String, Long>() // 包名 → 上次静默日志时间

    /** 包名 → 应用名缓存（PackageManager 查询不便宜，跳过成功才查一次）。 */
    private val appLabelCache = ConcurrentHashMap<String, String>() // 应用名缓存

    /**
     * 开屏复扫防重入标记：同一时刻最多只有一个待执行的延迟复扫。
     * 事件风暴下避免每个事件都排一个协程导致复扫堆积（§5.37）。
     */
    private val rescanPending = AtomicBoolean(false) // 是否已有待执行的复扫

    companion object {  // 静态常量
        /**
         * 开屏窗口时长（毫秒）：所有"基于关键词"的规则只在应用切到前台后的该时间窗内生效。
         * 开屏广告一般在冷启动数秒内出现，窗口取较短值以最大限度避免在应用内页误点。
         */
        private const val SPLASH_WINDOW_MS = 6000L  // 开屏窗口时长（毫秒）
        /**
         * 窗口错位重试等待（毫秒）：快速连续切换应用时，事件包名与 rootInActiveWindow 窗口包名短暂不一致，
         * 等待该时长后重取一次窗口快照再匹配（参考 GKD 去抖思路），避免直接丢弃导致漏跳。
         * ColorOS 冷启动切换动画可能超过单次等待，故配合 [CROSS_WINDOW_RETRY_COUNT] 多次重试。
         */
        private const val CROSS_WINDOW_RETRY_MS = 300L  // 单次窗口错位重试等待
        /** 窗口错位最多重试次数：覆盖更长的窗口切换动画（ColorOS 冷启动可能 > 300ms 才稳定）。 */
        private const val CROSS_WINDOW_RETRY_COUNT = 2  // 最多重试 2 次
        /**
         * 开屏复扫延迟（毫秒）：窗口内未跳过时，处理完当前事件后等待该时长主动重扫一次（§5.37）。
         * 背景：开屏广告常延迟 3-4 秒才渲染完成，期间页面静止不产生任何无障碍事件，
         * 纯事件驱动会在广告出现前耗尽尝试、广告出现后无事件触发而漏跳
         * （实测 08:44 哔哩哔哩：第 2 次 OCR 截到的还是广告前的落地页，之后窗口内零处理）。
         * 参考李跳跳"开屏期间持续扫描直到超时"与 GKD"快照重扫"的做法。
         */
        private const val RESCAN_DELAY_MS = 1200L  // 开屏复扫延迟
        /**
         * 空闲重入阈值（毫秒，§5.41 事件驱动解锁重置）：应用在前台停留超过该时长后再次产生
         * TYPE_WINDOW_STATE_CHANGED，大概率是"息屏/锁屏后回到前台"（Activity onResume），
         * 视为重新进入前台并重置开屏窗口——替代在 ColorOS 上被广播管控 SKIPPED 的 §5.34 广播路线。
         * 阈值取 30s：覆盖常见息屏时长，同时避免应用内正常操作流（<30s 的窗口变化）被误判。
         */
        private const val IDLE_REENTRY_MS = 30_000L  // 空闲重入判定阈值
        /**
         * 冷启动判定阈值（毫秒）：该应用距上次前台打开超过此时长视为冷启动（§5.38 B2）。
         * 冷启动保留高频 OCR（2s 节流，命中优先）；热启动（频繁切换）拉长 OCR 节流以省电，
         * 但仍保留窗口内至少一次兜底（不牺牲"热启动也可能弹广告"的场景，如哔哩哔哩）。
         */
        private const val COLD_LAUNCH_THRESHOLD_MS = 3 * 60 * 1000L  // 3 分钟
        /**
         * 静默路径采样日志间隔（毫秒，§5.40 C2）：无候选规则/窗口外丢弃等完全静默的 return 点，
         * 按包名采样输出 debug 日志（同一包名 30 秒最多一条），消除"为什么没处理"的观测盲区又不膨胀日志。
         */
        private const val SILENT_LOG_INTERVAL_MS = 30_000L  // 静默日志采样间隔
        /**
         * 多候选点击验证等待（毫秒，§5.42）：点击候选按钮后等待该时长再复查控件树，
         * 若"跳过"类节点已消失则判定点击生效（广告正在关闭/已关闭）。
         * 开屏广告倒计时最短 5s，600ms 内不可能自然走完，"节点仍在 = 点击无效"推断可靠。
         */
        private const val CANDIDATE_VERIFY_DELAY_MS = 600L  // 多候选点击验证等待
        /**
         * 多候选点击验证时最多重新匹配的节点数（§5.42）：验证只需判断"是否还有任一候选存在"，
         * 取 1 即可（matchAll 收集 1 个就短路返回），避免验证路径做多余遍历。
         */
        private const val CANDIDATE_VERIFY_MAX = 1  // 验证路径的匹配收集上限

        /** 系统 UI/核心包名前缀：这些界面永不参与"跳广告"，硬排除防误点（不依赖可变白名单）。 */
        private val SYSTEM_UI_PREFIXES = setOf(  // 系统界面包名前缀集合
            "com.android.systemui",  // 系统UI（状态栏/任务栏/最近任务/通知）
            "com.android.launcher",  // 桌面启动器
            "com.android.settings",  // 系统设置
            "com.android.incallui",  // 通话界面
            "com.coloros",  // ColorOS 系统组件（截屏/智能侧边栏/时钟等）
            "com.oplus",  // OPPO 系统组件（相机/账号/天气等）
            "com.heytap",  // heytap/ColorOS 系统组件
        )

        /** 判断包名是否属于系统 UI 界面（O(1) 前缀匹配，无 IO）。 */
        private fun isSystemUi(pkg: String): Boolean =  // 系统界面判断
            SYSTEM_UI_PREFIXES.any { pkg == it || pkg.startsWith("$it.") }  // 精确匹配或子包前缀
    }

    /**
     * 处理一次窗口事件（入口）。
     *
     * @param pkg 事件包名快照
     * @param cls 事件类名快照
     * @param fromWindowState 是否由 TYPE_WINDOW_STATE_CHANGED 触发（§5.41：空闲重入判定
     *        只信任窗口切换事件——Activity onResume 必产生之；contentChanged 高频且不代表回前台）
     */
    suspend fun handle(pkg: String?, cls: String?, fromWindowState: Boolean = false) { // 入口：处理事件
        // 锁内：判断 + 控件树匹配，返回待 OCR 的候选（null 表示无需 OCR）
        val ocrCandidates = lock.withLock { processEvent(pkg, cls, fromWindowState) } // 加锁处理（锁内只做轻量判断与节点匹配）
        // §5.38：OCR（截图 + MLKit 识别，耗时可达 1-2 秒）移出事件锁执行，
        // 避免识别期间阻塞其它应用事件排队（对齐 GKD 三线程隔离：查询/动作与事件分发解耦）。
        // 锁外并发执行是安全的：matchAndClick 内部有 inFlight AtomicBoolean 去重 + 按包名节流。
        if (ocrCandidates != null && pkg != null) { // 有 OCR 候选才锁外执行
            val attempt = ocr.matchAndClick(ocrCandidates, pkg, currentLaunchCold) // 锁外执行 OCR（冷/热启动节流不同，§5.38）
            lock.withLock { handleOcrResult(pkg, attempt) } // 回锁处理结果（改共享状态：节流/历史/打开记录）
        }
        // 统一出口：本轮处理结束，仍处于开屏窗口且未跳过 → 排程延迟复扫（§5.37）
        maybeScheduleRescan(pkg, cls) // 排程复扫（跳过成功或窗口过时自然不排）
    }

    /**
     * 处理 OCR 结果（在事件锁内调用，修改共享状态）。
     *
     * @param pkg 前台包名
     * @param attempt OCR 尝试结果（见 [OcrAttempt]）
     */
    private suspend fun handleOcrResult(pkg: String, attempt: OcrAttempt) { // 处理 OCR 结果
        when (attempt) { // 按结果类型分支
            is OcrAttempt.Executed -> { // 本次真实执行了截图+识别
                val ocrHit = attempt.hit // 取命中的规则（未命中为 null）
                if (ocrHit != null) { // OCR 命中
                    engine.markTriggered(ocrHit.id, System.currentTimeMillis()) // 标记规则触发
                    onSkipSucceeded(pkg, ocrHit, null) // 记录跳过成功
                } else { // 真实执行后仍未命中
                    launchStore.markNotSkipped(pkg, "OCR识别不到跳过按钮") // 标记"未跳过"并附原因（§5.36/§5.38）
                }
            }
            is OcrAttempt.Throttled -> { /* 被节流/in-flight 拦下未截图，不算尝试，保持原状态 */ }
        }
    }

    /**
     * 统一复扫排程出口（§5.37/§5.38）。
     *
     * 由 [handle] 在完整处理一轮（含锁外 OCR）后调用；跳过成功或窗口已过时自然不排程。
     */
    private fun maybeScheduleRescan(pkg: String?, cls: String?) { // 排程复扫（若仍在窗口内且未跳过）
        if (pkg == null) return // 无包名不排程
        // 与 processEvent 相同的短路：自身/系统UI/白名单事件不排复扫（否则 systemui 心跳会在窗口内反复触发无效复扫）
        if (pkg == service.packageName) return // 本应用自身不排
        if (isSystemUi(pkg)) return // 系统界面不排
        if (whitelist.isWhitelisted(pkg)) return // 白名单不排
        // 重新计算窗口条件（pkgForegroundAt/skippedThisLaunch 为成员变量，锁外读取也安全）
        val inWindow = (System.currentTimeMillis() - pkgForegroundAt) <= SPLASH_WINDOW_MS && !skippedThisLaunch // 是否仍处于开屏窗口
        if (inWindow) scheduleRescan(pkg, cls) // 窗口内且未跳过 → 排程延迟复扫
    }

    /**
     * 屏幕亮起/解锁时重置开屏检测。
     *
     * 息屏解锁后，若前台应用进程未回收（仅 onPause→onResume），包名不变，
     * [pkgForegroundAt] 与 [skippedThisLaunch] 不会重置，导致重新弹出的开屏广告被"已跳过"误放。
     * 因此把 [lastPkg] 置空，使应用重新可见产生的下一个事件被视为"重新切换"，自然重走开屏判定。
     */
    suspend fun onScreenOn() { // 屏幕亮起/解锁时重置开屏检测
        lock.withLock { // 加锁避免并发
            lastPkg = null // 强制下次事件视为切换，重新进入开屏窗口
            pkgForegroundAt = 0L // 清空前台时间
            skippedThisLaunch = false // 重置"已跳过"标记
            engine.resetThrottle() // 重置规则引擎节流
            ocr.resetThrottle() // 重置 OCR 按包名节流
            Logger.i("屏幕亮起/解锁，已重置开屏检测") // 记录重置（此前成功路径完全静默，无法验证 §5.34 是否生效）
        }
    }

    /**
     * 静默路径采样日志（§5.40 C2）：无候选规则、窗口外丢弃等完全静默的 return 点，
     * 按包名 30 秒采样输出一条 debug 日志——消除"为什么没处理"的观测盲区，又不刷屏。
     *
     * @param pkg 目标包名（采样键）
     * @param msg 静默原因描述（不含包名，方法内统一拼接）
     */
    private fun logSilent(pkg: String, msg: String) { // 采样日志方法
        val now = System.currentTimeMillis() // 当前时间
        if (now - (silentLogAt[pkg] ?: 0L) < SILENT_LOG_INTERVAL_MS) return // 采样窗口内静默跳过
        silentLogAt[pkg] = now // 更新该包名采样时间
        Logger.d("$msg($pkg)") // 输出 debug 日志
    }

    private suspend fun processEvent(pkgRaw: String?, cls: String?, fromWindowState: Boolean): List<Rule>? { // 内部：实际处理逻辑，返回待 OCR 候选（null=无需 OCR）
        val pkg = pkgRaw ?: return null // 取事件来源包名，无则返回
        // 绝不处理本应用自身窗口：否则通用兜底规则会匹配到小狐自己界面上的"跳过/关闭/关闭服务"等文字，
        // 自动点击电源按钮（contentDescription="关闭服务"）→ 跳系统无障碍设置 → 返回后再次自点 → 无限跳转死循环。
        if (pkg == service.packageName) { // 事件来自本应用自身
            Logger.d("忽略本应用自身窗口事件") // 记录 debug
            return null // 直接短路，不做任何匹配/点击
        }
        // 系统 UI 界面硬排除：设置/桌面/系统UI等永不参与跳广告（防通用兜底误点，
        // 如无障碍设置页"小狐 - 广告自动跳过"被点击跳回 APP）。独立于可变白名单，作为硬性短路。
        if (isSystemUi(pkg)) { // 包名属于系统界面
            Logger.d("忽略系统界面 $pkg") // 记录 debug
            return null // 直接短路，不做任何匹配/点击
        }
        // 白名单检查：O(1) HashSet 查询，必须在候选筛选前短路
        if (whitelist.isWhitelisted(pkg)) { // 包名在白名单
            Logger.d("$pkg 在白名单内，跳过处理") // 记录 debug 日志
            return null // 直接返回
        }
        // 应用切换时重置节流，并记录进入前台的时间（用于界定开屏窗口）
        val now = System.currentTimeMillis() // 当前时间戳
        // §5.41 空闲重入（事件驱动解锁重置）：包名未变但前台停留超过 IDLE_REENTRY_MS 后再次
        // 出现 TYPE_WINDOW_STATE_CHANGED（Activity onResume 必产生），大概率是息屏/锁屏后回到前台
        // ——ColorOS 广播管控会 SKIPPED 掉 SCREEN_ON/USER_PRESENT（实测连前台服务进程也被跳过，
        // 而同进程 LeakCanary 的 SCREEN_OFF 能正常投递，证明是 SCREEN_ON 定向筛选），§5.34 广播
        // 路线在此类 ROM 上不可用，故改由事件流自身判定。只信任窗口切换事件，contentChanged 不触发
        //（高频且不代表回前台）；复扫（§5.37）也不触发（复扫仅在开屏窗口内排程，不会满足空闲条件）。
        val isIdleReentry = pkg == lastPkg && fromWindowState && (now - pkgForegroundAt) > IDLE_REENTRY_MS // 是否空闲重入
        if (pkg != lastPkg || isIdleReentry) { // 包名变化或空闲重入，均视为（重新）进入前台
            if (isIdleReentry) { // 空闲重入：显式记录（验证解锁重置是否生效的关键观测点）
                Logger.i("前台停留 ${(now - pkgForegroundAt) / 1000}s 后重入 $pkg，重置开屏检测（§5.41）") // 记录重入
            }
            engine.resetThrottle() // 重置规则引擎节流
            ocr.resetThrottle() // 重置 OCR 按包名节流，避免冷启动被历史时间戳误拦
            // 冷启动判定（§5.38 B2）：须在 onOpened 落库前读取"上一次打开时间"（lastOpenAt 返回的即上一次）
            val prevOpen = launchStore.lastOpenAt(pkg) // 该包名最近一次历史打开时间（无则为 null）
            currentLaunchCold = prevOpen == null || (now - prevOpen) > COLD_LAUNCH_THRESHOLD_MS // 无记录或超阈值 = 冷启动
            lastPkg = pkg // 更新上次包名
            pkgForegroundAt = now // 记录本次进入前台时间
            skippedThisLaunch = false // 新的一次进入，重置"已跳过"标记
            launchStore.onOpened(resolveAppName(pkg), pkg) // 记录本次应用打开（初始状态无广告）
            Logger.d("切换到 $pkg") // 记录切换
        }
        val candidates = engine.candidates(pkg, cls, now) // 取出候选规则
        if (candidates.isEmpty()) { // 无候选（该应用无任何可用规则）
            logSilent(pkg, "无候选规则") // §5.40 C2：采样记录静默路径
            return null // 无候选直接返回
        }
        // 注意（§5.36）：此处不再把"存在专属规则"直接标记为"未跳过"——热启动无广告/广告未填充时
        // 同样有专属规则，却从未做过任何匹配尝试，提前标记会让"应用打开记录"出现大量
        // "有广告没跳过"的假象误导用户。改为在下方节点匹配/OCR 真实执行后仍未命中时才标记。
        // 系统性收敛：所有"基于关键词"的规则(TEXT/DESC/OCR，含应用专用与通用)只在开屏窗口内生效——
        // 即刚切到前台 SPLASH_WINDOW_MS 内、且本次尚未成功跳过。离开启动阶段后不再匹配任何文字，
        // 避免在应用内页(淘宝"我的/订单"、京东首页等)把"关闭/已关闭/取消/×"等正常状态或功能文案误当广告点击。
        // 只有精确的 ID 规则(match.type==ID，直指特定广告控件)不受时间窗限制。
        val inSplashWindow = (now - pkgForegroundAt) <= SPLASH_WINDOW_MS && !skippedThisLaunch // 是否仍处于开屏窗口
        val effective = candidates.filter { it.match.type == MatchType.ID || inSplashWindow } // 关键词规则仅开屏窗口保留
        if (effective.isEmpty()) { // 过滤后无候选（窗口外/已跳过，关键词规则被收敛）
            logSilent(pkg, "开屏窗口外丢弃关键词规则") // §5.40 C2：采样记录静默路径
            return null // 过滤后无候选直接返回
        }

        var root = service.rootInActiveWindow ?: run { // 取当前窗口根节点（var 便于错位重试时替换）
            Logger.d("rootInActiveWindow 为 null") // 记录 debug
            return null // 取不到直接返回
        }
        // 关键一致性校验：事件来源包名（快照）必须与"当前活动窗口"的真实包名一致。
        // 服务重连/窗口切换瞬间，event.packageName 可能指向旧窗口，而 rootInActiveWindow 已是新窗口，
        // 二者错位会导致拿旧包名的规则去匹配新窗口的节点树（曾出现：拿微信/李跳跳的事件去匹配
        // 小狐自己界面的"服务已开启，自动跳过广告中"里的"跳过"，误点并卡死 UI）。此处用 root 真实包名兜底，不一致则重试。
        val rootPkg = root.packageName?.toString() // 取活动窗口真实包名
        if (rootPkg != pkg) { // 事件包名与窗口包名不一致
            // 快速连续切换应用时，窗口切换动画期间的短暂错位很常见。参考 GKD 去抖思路：
            // 延迟等待窗口稳定后重取快照再匹配，仍错位才丢弃，避免直接丢弃导致漏跳。
            // ColorOS 冷启动动画可能较长，故最多重试 CROSS_WINDOW_RETRY_COUNT 次。
            val staleRoot = root // 暂存旧窗口，重试成功后回收
            var retryRoot: AccessibilityNodeInfo? = null // 重试窗口快照
            var lastRetryPkg: String? = null // 最后一次重试看到的窗口包名（用于日志）
            for (attempt in 1..CROSS_WINDOW_RETRY_COUNT) { // 最多重试 N 次
                delay(CROSS_WINDOW_RETRY_MS) // 等待窗口切换动画稳定
                retryRoot = service.rootInActiveWindow // 重取窗口快照
                lastRetryPkg = retryRoot?.packageName?.toString() // 记录本次窗口包名
                if (lastRetryPkg == pkg) break // 窗口已稳定到目标应用，结束重试
                NodeUtils.safeRecycle(retryRoot) // 未稳定则回收本次快照
                retryRoot = null // 清空，下次重试重新取
            }
            if (retryRoot != null) { // 重试成功，窗口已稳定到目标应用
                NodeUtils.safeRecycle(staleRoot) // 回收旧窗口，避免泄漏
                root = retryRoot // 用新窗口继续匹配
            } else { // 仍错位（或窗口已切走/为 null）
                NodeUtils.safeRecycle(staleRoot) // 回收旧窗口
                Logger.d("跳过错位事件：事件包名 $pkg 与窗口包名 ${lastRetryPkg ?: "null"} 不一致（重试后）") // 记录 debug
                return null // 仍错位，保留防误点语义
            }
        }

        // 节点匹配
        try { // 保证 root 在 finally 中被回收
            // 非 OCR 规则先做控件树匹配；OCR 类型规则留给下方兜底通道统一处理
            val nodeRules = effective.filter { it.match.type != MatchType.OCR } // 非 OCR 规则子集
            for (rule in nodeRules) { // 遍历候选规则（已按开屏窗口收敛通用规则）
                // §5.42 多候选匹配：收集全部命中节点（如小蚕"双跳过"：右上角倒计时环按钮 + 右下角普通按钮），
                // 单取首个可能恰好是"点击被 SDK 吞掉"的倒计时锁死按钮，需全部候选交由 executeHits 逐个尝试
                val hits = matcher.matchAll(root, rule) // 在控件树中匹配，收集候选节点
                if (hits.isEmpty()) continue // 无命中跳过
                Logger.i("命中规则 ${rule.id} (${rule.name})，候选 ${hits.size} 个") // 记录命中与候选数
                // §5.40 D1：执行前二次窗口校验——匹配期间（含错位重试最长 600ms）窗口可能已切走，
                // 执行动作前核对 rootInActiveWindow 包名，防止把命中动作落到新窗口（跨窗口误点）。
                // 与 §5.39 D1-lite（OCR 通道）对称；校验失败终止本轮（窗口已不属于目标应用，后续规则也不再执行）。
                val fgRoot = service.rootInActiveWindow // 取当前活动窗口根节点
                val fgPkg = fgRoot?.packageName?.toString() // 当前窗口真实包名
                NodeUtils.safeRecycle(fgRoot) // 用完立即回收（只读包名，用完即弃）
                if (fgPkg != pkg) { // 前台已切走
                    Logger.d("命中 ${rule.id} 但前台已切走($pkg -> $fgPkg)，放弃执行") // 记录放弃原因
                    hits.forEach(NodeUtils::safeRecycle) // 回收全部命中节点，避免泄漏
                    return null // 终止本轮处理
                }
                // 先提取命中文本（节点稍后会被 recycle）
                val matchedText = (hits.first().text ?: hits.first().contentDescription)?.toString() // 取首个命中文本/描述
                try { // 保证 hits 在 finally 中被回收
                    val ok = executeHits(pkg, rule, hits) // 执行规则动作（§5.42 多候选逐个点击）
                    if (ok) { // 执行成功
                        engine.markTriggered(rule.id, System.currentTimeMillis()) // 标记规则已触发节流
                        onSkipSucceeded(pkg, rule, matchedText) // 记录跳过成功
                        return null // 已跳过，无需 OCR（复扫由 handle 按 skippedThisLaunch 判断，不会排程）
                    }
                } finally {
                    hits.forEach(NodeUtils::safeRecycle) // 回收全部命中节点
                }
            }
            // 节点匹配真实执行过（nodeRules 非空）且全部未命中 → 标记"未跳过"并附原因（§5.36）。
            if (nodeRules.isNotEmpty()) { // 存在真实执行过控件树匹配的规则
                launchStore.markNotSkipped(pkg, "开屏窗口内控件树未匹配到跳过文字") // 标记未跳过 + 原因（§5.38）
            }

            // OCR 兜底：此处只算出候选并返回，由 handle 在锁外执行截图识别（§5.38 移出事件锁）
            val ocrEnabled = ocrEnabledFlow.value // 读内存快照（不再锁内 first() 读 DataStore）
            if (!ocrEnabled) return null // 未开启直接返回
            val ocrCandidates = effective.filter { it.match.type == MatchType.OCR } // 取 OCR 类型候选（同样受开屏窗口收敛）
            if (ocrCandidates.isEmpty()) return null // 无 OCR 候选直接返回
            Logger.d("OCR 兜底启动 (${ocrCandidates.size} 条候选)") // 记录 OCR 启动
            return ocrCandidates // 交由 handle 锁外执行
        } finally {
            NodeUtils.safeRecycle(root) // 回收根节点（复扫排程已移到 handle 统一出口 §5.38）
        }
    }

    /**
     * 执行规则动作（§5.42 多候选逐个点击）。
     *
     * 背景：小蚕惠生活等开屏广告渲染多个同文案"跳过"按钮——右上角倒计时环按钮在光带
     * 转满前点击被 SDK 吞掉（dispatchGesture 返回 true 但无响应），右下角普通按钮才
     * 立即可点。旧逻辑只点 DFS 首个节点，若恰好取到倒计时锁死按钮，且规则 throttleMs
     * （5s）内无第二次尝试，广告只能等 5s 倒计时自然走完（2026-09-30 10:07 实录）。
     *
     * 策略：
     * - 单候选：保持历史行为，点一次即返回（不引入额外验证延迟，避免误点已切换的页面）。
     * - 多候选：点击候选 i → 等 600ms → 复查控件树规则是否仍命中：
     *   - 不再命中 = 广告已关（倒计时 5s 走不完 600ms，节点消失只能因点击生效），成功返回；
     *   - 仍命中 = 候选 i 无效（倒计时锁死/位置错位），点下一个候选，直至用尽。
     *   全部候选点完仍未消失也返回 true（真实手势已发出，避免误标"未跳过"触发重复动作）。
     *
     * 验证期间窗口包名若已切走（[ruleStillHits] 返回 false），视为结束：可能点击已生效
     * 进入目标页，或用户手动切走，两种情况都不应继续点击旧候选。
     *
     * @param pkg 目标应用包名（验证时核对前台窗口）
     * @param rule 待执行规则（取动作配置）
     * @param hits 全部命中候选节点（调用方负责回收）
     * @return 是否已执行点击动作（语义与旧版 execute 返回值一致）
     */
    private suspend fun executeHits( // 入口：多候选逐个点击（§5.42）
        pkg: String, // 目标应用包名
        rule: Rule, // 待执行规则
        hits: List<AccessibilityNodeInfo> // 全部命中候选节点
    ): Boolean { // 返回是否已执行点击动作
        // 单候选：维持历史行为（点一次即结束），不引入验证延迟
        if (hits.size <= 1) { // 仅 0/1 个候选
            return executor.execute(rule.action, node = hits.firstOrNull()) // 直接执行（与旧逻辑等价）
        }
        var lastOk = false // 最后一次点击手势是否发出（用于全候选用尽时的返回值）
        for (index in hits.indices) { // 逐个候选尝试
            val ok = executor.execute(rule.action, node = hits[index]) // 执行当前候选动作
            if (ok) lastOk = true // 手势已发出，记录
            if (!ok) continue // 手势发出失败（如节点失效），直接试下一个候选
            if (index == hits.lastIndex) break // 已是最后一个候选，点击发出即结束
            delay(CANDIDATE_VERIFY_DELAY_MS) // 等待广告响应（§5.42：600ms 内倒计时走不完）
            if (!ruleStillHits(pkg, rule)) { // 复查：规则不再命中（广告已关）或窗口已切走
                Logger.i("候选 ${index + 1}/${hits.size} 已生效，广告关闭") // 记录生效
                return true // 点击已生效，成功返回
            }
            Logger.i("候选 ${index + 1}/${hits.size} 未生效（疑似倒计时锁死），尝试下一候选") // 记录未生效
        }
        return lastOk // 全候选用尽：返回是否有点击真实发出
    }

    /**
     * 验证规则在当前活动窗口是否仍命中任一节点（§5.42 点击后复查）。
     *
     * 供 [executeHits] 在点击候选后判断广告是否已关闭：
     * - 取当前 rootInActiveWindow 重新匹配（旧节点快照不会自动更新，必须重取）；
     * - 窗口包名与目标应用不一致时返回 false（窗口已切走，不再点击，防止跨窗口误点）；
     * - 窗口为 null（无活动窗口）同样返回 false，视为广告已关闭/窗口已销毁。
     *
     * @param pkg 目标应用包名
     * @param rule 待复查的规则
     * @return true = 规则仍命中（广告还在）；false = 不再命中/窗口切走/窗口销毁
     */
    private fun ruleStillHits(pkg: String, rule: Rule): Boolean { // 入口：点击后复查规则是否仍命中
        val root = service.rootInActiveWindow ?: return false // 无活动窗口视为已关闭
        try { // 保证 root 在 finally 中被回收
            if (root.packageName?.toString() != pkg) return false // 窗口已切走（点击生效跳页或用户操作），不再点击
            return matcher.matchAll(root, rule, CANDIDATE_VERIFY_MAX).isNotEmpty() // 仍能命中至少一个节点 = 广告还在
        } finally {
            NodeUtils.safeRecycle(root) // 回收复查用的根节点
        }
    }

    /**
     * 安排一次开屏延迟复扫（§5.37）。
     *
     * 防重入：同一时刻最多一个 pending 复扫（事件风暴下不堆积）；
     * 复扫执行时同样走 [handle] 的锁与护栏；若复扫后仍未跳过且仍在窗口内，
     * 会再次排程形成"每 1.2 秒一扫"的链条，直到窗口关闭（6s）或跳过成功。
     * 服务销毁时 scope 取消，pending 复扫随之取消，无泄漏。
     */
    private fun scheduleRescan(pkg: String, cls: String?) { // 排程延迟复扫
        if (!rescanPending.compareAndSet(false, true)) return // 已有待执行复扫，去重
        scope.launch { // 服务作用域协程，服务销毁时自动取消
            try { // 保证标记一定被释放
                delay(RESCAN_DELAY_MS) // 等待广告加载/渲染（实测广告常延迟 3-4 秒出现）
                Logger.d("开屏复扫 $pkg") // 记录复扫（观测复扫链是否工作）
                handle(pkg, cls) // 复用完整处理链路（自我短路/系统UI排除/白名单/一致性校验等全部护栏）
            } catch (ce: CancellationException) { // 协程取消（服务销毁）
                throw ce // 正常取消向上重抛，不吞取消语义
            } finally {
                rescanPending.set(false) // 释放防重入标记，允许下一次排程
            }
        }
    }

    private suspend fun onSkipSucceeded(pkg: String, rule: Rule, matchedText: String?) { // 内部：跳过成功后处理
        skippedThisLaunch = true // 本次进入已成功跳过：关闭通用兜底，避免随后在首页/信息流误点
        settings.incrementTotalSkip() // 累计跳过计数
        history.record(resolveAppName(pkg), rule, rule.action.type, matchedText, pkg) // 写入历史记录（传实际事件包名，修复通用规则落库空包名）
        launchStore.markSkipped(pkg) // 将本次打开记录升级为"已跳过"
        val enableNoti = skipNotiEnabledFlow.value // 读内存快照（通知开关）
        if (enableNoti) { // 通知开启
            SkipNotifier.notify(service, rule.name) // 发送跳过通知
        }
    }

    /** 解析包名对应的应用名（带缓存，查不到时回退包名）。 */
    private fun resolveAppName(pkg: String): String = appLabelCache.getOrPut(pkg) { // 内部：取应用名，带缓存
        runCatching { // 容错执行
            val pm = service.packageManager // 取 PackageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() // 查应用名并转字符串
        }.getOrDefault(pkg) // 失败时回退为包名
    }
}
