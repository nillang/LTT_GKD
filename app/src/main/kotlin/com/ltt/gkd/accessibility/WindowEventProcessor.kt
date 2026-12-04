package com.ltt.gkd.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import com.ltt.gkd.action.ActionExecutor
import com.ltt.gkd.data.app.WhitelistStore
import com.ltt.gkd.data.history.SkipHistoryStore
import com.ltt.gkd.data.launch.AppLaunchStore
import com.ltt.gkd.data.launch.AdSignalDetector
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.ocr.OcrAttempt
import com.ltt.gkd.ocr.OcrManager
import com.ltt.gkd.ocr.SplashGate
import com.ltt.gkd.data.rule.ActionType
import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleEngine
import com.ltt.gkd.data.rule.RuleMatcher
import com.ltt.gkd.data.rule.RuleRepository
import com.ltt.gkd.accessibility.scan.BudgetedDfs
import com.ltt.gkd.accessibility.scan.FastQuery
import com.ltt.gkd.accessibility.scan.MissDumpRecorder
import com.ltt.gkd.accessibility.scan.ScanOutcome
import com.ltt.gkd.accessibility.scan.ScanRequest
import com.ltt.gkd.accessibility.scan.ScanScheduler
import com.ltt.gkd.accessibility.scan.SkipEngineFlags
import com.ltt.gkd.accessibility.scan.SkipScanner
import com.ltt.gkd.gesture.GestureSimulator
import com.ltt.gkd.util.AppLabelResolver
import com.ltt.gkd.util.Logger
import com.ltt.gkd.util.NodeUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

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

    private val lock = Mutex() // 只保护共享状态读写（R-M5：匹配/OCR/delay/历史落盘一律在锁外）

    /** 单一事件在飞标记：并发事件直接丢弃，保证"一次开屏最多点一次"（R-M5）。 */
    private val attemptInFlight = AtomicBoolean(false)

    /**
     * 开屏会话（2026-12-03）：进程级共享，无障碍重连不归零、与 S4 通道共用。
     * 旧逻辑（按服务实例保存 + §5.41 空闲重入）已归档至 archive/legacy-splash-2026-12-03.zip。
     */
    private val session = SplashSession.shared

    /**
     * 新版跳过引擎（方案-跳过引擎重构，§5.69）：构造时取开关快照，切换后下次服务重连生效。
     * 开屏窗口内的匹配交给 [scheduler] + [scanner]（快速查询、合并调度、三类候选、二次机会）；
     * 窗口外（仅 ID 规则）与开关关闭时走原路径。
     */
    private val newEngine = SkipEngineFlags.newEngine
    private val scanner by lazy { SkipScanner(service, executor, GestureSimulator(service)) }
    private val scheduler by lazy { ScanScheduler(scope, { launchGeneration }) { r -> runScan(r) } }
    private val missDump by lazy {
        MissDumpRecorder(
            service.getSharedPreferences(MissDumpRecorder.PREFS_NAME, android.content.Context.MODE_PRIVATE),
            System::currentTimeMillis
        )
    }

    /** 前台切换代数：动作/OCR 提交前校验，防止旧事件把结果写到新一次启动上。 */
    private val launchGeneration get() = session.generation
    private val lastPkg get() = session.currentPkg // 上次事件包名，用于检测应用切换
    private val pkgForegroundAt get() = session.foregroundAt // 当前应用切到前台的时间戳，用于界定"开屏窗口"
    private val skippedThisLaunch get() = session.skipped // 本次进入该应用是否已成功跳过（跳过后即关闭通用兜底，避免误点首页）
    @Volatile // 保证多线程可见性
    private var currentLaunchCold = true // 本次进入该应用是否为冷启动（§5.38 B2：热启动拉长 OCR 节流）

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
        /** 新引擎：窗口结束检查在窗口关闭后再等的时长（让最后一轮扫描先完成）。 */
        private const val WINDOW_END_GRACE_MS = 50L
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

        /**
         * 判断包名是否属于系统 UI 界面（O(1) 前缀匹配，无 IO）。
         *
         * 判定清单已抽出到 [SkipOrchestrator.isSystemUi]，供 S4 UiAutomation 通道共用。
         */
        private fun isSystemUi(pkg: String): Boolean =  // 系统界面判断
            SkipOrchestrator.isSystemUi(pkg)  // 委托共享判定
    }

    /**
     * 处理一次窗口事件（入口）。
     *
     * @param pkg 事件包名快照
     * @param cls 事件类名快照
     * @param fromWindowState 是否由 TYPE_WINDOW_STATE_CHANGED 触发（§5.41：空闲重入判定
     *        只信任窗口切换事件——Activity onResume 必产生之；contentChanged 高频且不代表回前台）
     */
    suspend fun handle(
        pkg: String?,
        cls: String?,
        fromWindowState: Boolean = false,
        trigger: String = if (fromWindowState) "ws" else "content"
    ) { // 入口：处理事件
        if (newEngine) { // 新引擎：事件只更新会话状态并提交扫描请求，不读节点树、不丢事件
            processEvent(pkg, cls, fromWindowState, trigger)
            return
        }
        // R-M5：并发事件直接丢弃（旧实现用大锁串行化，后续事件会排队并在锁外延迟后重复点击）。
        if (!attemptInFlight.compareAndSet(false, true)) { // 已有事件在处理
            pkg?.let { logSilent(it, "事件处理中，丢弃并发事件") } // 采样记录，避免刷屏
            pkg?.let { traceScan(it, trigger, "dropped_inflight", 0L) } // 开屏计时追蹤
            return // 直接返回，保证单次开屏只执行一轮
        }
        val traceStart = android.os.SystemClock.uptimeMillis() // 开屏计时追蹤：本轮耗时起点
        try { // 保证在飞标记一定释放
            // 锁只覆盖状态判断（包名切换/节流/候选筛选），节点匹配与 OCR 在锁外执行。
            val outcome = processEvent(pkg, cls, fromWindowState) // 处理事件（内部仅短锁）
            pkg?.let {
                val result = when {
                    session.skipped && session.currentPkg == it -> "skipped"
                    outcome != null -> "ocr"
                    else -> "no_hit"
                }
                traceScan(it, trigger, result, android.os.SystemClock.uptimeMillis() - traceStart)
            }
            // §5.38：OCR（截图 + MLKit 识别）在锁外执行；matchAndClick 内部有 inFlight 去重。
            if (outcome != null && pkg != null) { // 有 OCR 候选
                val attempt = ocr.matchAndClick(
                    outcome.ocrCandidates,
                    pkg,
                    outcome.cold,
                    outcome.allowFullScreen
                ) // 锁外 OCR（冷/热启动节流不同）
                commitOcrResult(pkg, attempt, outcome.adSignal, outcome.generation) // 提交结果（仅短锁改状态）
            }
        } finally {
            attemptInFlight.set(false) // 释放并发控制
        }
        // 统一出口：本轮处理结束，仍处于开屏窗口且未跳过 → 排程延迟复扫（§5.37）
        maybeScheduleRescan(pkg, cls) // 排程复扫（跳过成功或窗口过时自然不排）
    }

    /**
     * 本轮事件的状态快照（锁内计算，锁外使用）。
     *
     * @param ocrCandidates 待执行的 OCR 规则
     * @param adSignal 控件树广告信号
     * @param allowFullScreen 是否允许全屏 OCR
     * @param generation 生成本快照时的前台代数
     * @param cold 本次是否冷启动（OCR 节流策略用）
     */
    private data class EventOutcome(
        val ocrCandidates: List<Rule>,
        val adSignal: AdSignalDetector.Signal,
        val allowFullScreen: Boolean,
        val generation: Long,
        val cold: Boolean
    )

    /**
     * 按广告信号写入本次打开结论。
     *
     * 只有控件树出现广告特征才记"未跳过"；无特征记"确认无广告"；
     * 控件树为空/无文本记"无法判断"——修正旧口径"有规则即未跳过"的失真统计。
     */
    private fun classifyLaunch(pkg: String, signal: AdSignalDetector.Signal, notSkippedReason: String) { // 写入分类结论
        when (SkipOrchestrator.classification(signal)) { // 纯逻辑归类（R-M11）
            SkipOrchestrator.LaunchClassification.NOT_SKIPPED -> launchStore.markNotSkipped(pkg, notSkippedReason) // 有广告特征但没跳过
            SkipOrchestrator.LaunchClassification.NO_AD -> launchStore.markNoAd(pkg) // 确认无广告
            SkipOrchestrator.LaunchClassification.UNKNOWN -> launchStore.markUnknown(pkg, "控件树无可判定信号") // 不能下结论
        }
    }

    /**
     * 提交 OCR 结果（锁外执行 OCR 后调用；内部只在写共享状态时短锁）。
     *
     * @param pkg 前台包名
     * @param attempt OCR 尝试结果（见 [OcrAttempt]）
     * @param adSignal 控件树广告信号
     * @param generation 生成本轮快照时的前台代数
     */
    private suspend fun commitOcrResult(
        pkg: String,
        attempt: OcrAttempt,
        adSignal: AdSignalDetector.Signal,
        generation: Long
    ) { // 提交 OCR 结果
        when (attempt) { // 按结果类型分支
            is OcrAttempt.Executed -> { // 本次真实执行了截图+识别
                val ocrHit = attempt.hit // 取命中的规则（未命中为 null）
                if (ocrHit != null) { // OCR 命中
                    onSkipSucceeded(pkg, ocrHit, null, generation) // 记录跳过成功（内部校验代数）
                } else { // 真实执行后仍未命中
                    classifyLaunch(pkg, adSignal, "OCR识别不到跳过按钮") // 按广告信号决定未跳过/无广告/无法判断
                }
            }
            is OcrAttempt.Throttled -> classifyLaunch(pkg, adSignal, "OCR被节流且控件树未匹配") // 没有真实 OCR 尝试，但仍可按控件树信号归类
            // 截图能力缺失时 OCR 没跑，但控件树信号本身是可信证据（P0-#8 修正后不再"见数字即广告"），
            // 因此照常按 adSignal 归类；否则仅有 OCR 规则的开屏记录会永远停在"待定"。
            is OcrAttempt.Unavailable -> classifyLaunch(pkg, adSignal, "OCR不可用（未声明截图能力）")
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
        lock.withLock { // 加锁避免并发（纯内存操作，无 IO/无延时）
            session.onScreenOn() // 清空前台/已跳过并递增代数：下次事件视为切换，此前在途结果不得再提交
            engine.resetThrottle() // 重置规则引擎节流
            ocr.resetThrottle() // 重置 OCR 按包名节流
            Logger.i("屏幕亮起/解锁，已重置开屏检测") // 记录重置（此前成功路径完全静默，无法验证 §5.34 是否生效）
        }
    }

    /**
     * 开屏计时追蹤（2026-12-03，诊断"按钮已出现却晚 2 秒才点"）：只在本应用开屏窗口内记 I 级日志，
     * 记录距切换的毫秒数、触发来源（ws/content/rescan）、本轮耗时与结果，平时不产生日志。
     */
    private fun traceScan(pkg: String, trigger: String, result: String, tookMs: Long) {
        if (session.currentPkg != pkg) return
        val dt = System.currentTimeMillis() - session.foregroundAt
        if (dt > SPLASH_WINDOW_MS + RESCAN_DELAY_MS) return // 只追蹤开屏窗口（含最后一次复扫）
        Logger.i("event=splash_scan pkg=$pkg dt=$dt trig=$trigger took=$tookMs result=$result")
    }

    /** 新引擎：一次新的开屏开始——清扫描状态、排开屏节拍、排窗口结束检查。 */
    private fun onNewLaunch(pkg: String, cls: String?, generation: Long) {
        scanner.onNewLaunch()
        val foregroundAt = session.foregroundAt
        scheduler.armBeats(pkg, cls, generation, foregroundAt, System::currentTimeMillis)
        scope.launch {
            delay((foregroundAt + SPLASH_WINDOW_MS + WINDOW_END_GRACE_MS - System.currentTimeMillis()).coerceAtLeast(0))
            if (generation == launchGeneration && !session.skipped) runCatching { onWindowEnd(pkg) }
                .onFailure { Logger.w("开屏窗口结束检查异常（已兜底）", it) }
        }
    }

    /** 新引擎：执行一轮扫描（调度器串行调用）。窗口根只在这里读取一次。 */
    private suspend fun runScan(r: ScanRequest) = try {
        runScanInner(r)
    } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Logger.w("event=splash_scan_error pkg=${r.pkg}", t) // 调度器吞掉异常，必须在此留痕
    }

    /** 安静返回点按"原因 + 包名"采样记录（2026-12-04：真机出现切换后零扫描，无从判断卡在哪）。 */
    private fun scanSkip(pkg: String, why: String) {
        val key = "$why:$pkg"
        val now = System.currentTimeMillis()
        val last = scanSkipLoggedAt[key]
        if (last != null && now - last < SILENT_LOG_INTERVAL_MS) return
        scanSkipLoggedAt[key] = now
        Logger.i("event=splash_scan_skip pkg=$pkg why=$why") // Logger.sampled 只在 verbose 输出，正式版需要 I 级
    }

    private val scanSkipLoggedAt = ConcurrentHashMap<String, Long>()

    private suspend fun runScanInner(r: ScanRequest) {
        val now = System.currentTimeMillis()
        if (r.generation != launchGeneration) return scanSkip(r.pkg, "generation")
        if (session.currentPkg != r.pkg) return scanSkip(r.pkg, "session=${session.currentPkg}")
        if (!session.inWindow(now)) return scanSkip(r.pkg, "out_of_window")
        val root = service.rootInActiveWindow ?: return scanSkip(r.pkg, "no_root")
        try {
            val rootPkg = root.packageName?.toString()
            if (rootPkg != r.pkg) return scanSkip(r.pkg, "root=$rootPkg") // 窗口尚未稳定到目标应用：交给下一个事件/节拍
            val rules = SkipOrchestrator.effectiveCandidates(engine.candidates(r.pkg, r.cls, now), true)
            if (rules.isEmpty()) return scanSkip(r.pkg, "no_rules")
            val start = android.os.SystemClock.uptimeMillis()
            val q0 = FastQuery.queryCount
            val dm = service.resources.displayMetrics
            val out = scanner.scan(
                root, r.pkg, rules, now - session.foregroundAt, dm.widthPixels, dm.heightPixels,
                beat = r.trigger == "beat"
            )
            val result = when (out) {
                is ScanOutcome.Skipped -> "skipped cat=${out.category}"
                is ScanOutcome.NoHit -> "no_hit ad=${out.adSignal}"
            }
            Logger.i(
                "event=splash_scan pkg=${r.pkg} dt=${now - session.foregroundAt} trig=${r.trigger} " +
                    "took=${android.os.SystemClock.uptimeMillis() - start} q=${FastQuery.queryCount - q0} " +
                    "coalesced=${scheduler.coalescedCount} result=$result"
            )
            if (out is ScanOutcome.Skipped) onSkipSucceeded(r.pkg, out.rule, out.matchedText, r.generation)
        } finally {
            NodeUtils.safeRecycle(root)
        }
    }

    /** 新引擎：开屏窗口结束仍未跳过——归类本次打开，必要时记录漏跳现场。 */
    private fun onWindowEnd(pkg: String) {
        val root = service.rootInActiveWindow ?: return
        try {
            if (root.packageName?.toString() != pkg) return
            val ad = scanner.sawAdSignal || FastQuery.anyText(root, SkipScanner.AD_KEYWORDS)
            classifyLaunch(
                pkg,
                if (ad) AdSignalDetector.Signal.PRESENT else AdSignalDetector.Signal.ABSENT,
                "新引擎：开屏窗口内未找到可安全点击的跳过按钮"
            )
            if (!ad || !missDump.shouldDump(pkg)) return
            val kept = BudgetedDfs.collect(
                root, SkipScanner.SLOW_PATH_DEADLINE_MS, SkipScanner.SLOW_PATH_MAX_NODES,
                android.os.SystemClock::uptimeMillis
            ) { true }
            try {
                val h = service.resources.displayMetrics.heightPixels
                Logger.i("event=splash_miss_dump ${missDump.format(pkg, kept.map { it.view }, h)}")
                missDump.record(pkg)
            } finally {
                kept.forEach { if (it.node !== root) NodeUtils.safeRecycle(it.node) }
            }
        } finally {
            NodeUtils.safeRecycle(root)
        }
    }

    /**
     * 新版开屏会话切换（调用方须持有 [lock]）；切换时记一条 I 级日志，便于真机核对每次窗口为何重开。
     *
     * @return 是否开启了新的开屏窗口
     */
    private fun switchSession(pkg: String, fromWindowState: Boolean, now: Long): Boolean {
        val from = session.currentPkg
        val switched = session.onEvent(pkg, fromWindowState, transient = false, now = now)
        if (switched) Logger.i("event=splash_switch pkg=$pkg from=${from ?: "none"} ws=$fromWindowState")
        return switched
    }

    /**
     * 静默路径采样日志（§5.40 C2）：无候选规则、窗口外丢弃等完全静默的 return 点，
     * 按包名 30 秒采样输出一条 debug 日志——消除"为什么没处理"的观测盲区，又不刷屏。
     *
     * @param pkg 目标包名（采样键）
     * @param msg 静默原因描述（不含包名，方法内统一拼接）
     */
    private fun logSilent(pkg: String, msg: String) { // 采样日志方法
        // 统一走 Logger.sampled：按"原因 + 包名"独立 30 秒采样，避免为每种静默原因各维护一张表
        Logger.sampled("silent:$msg:$pkg", SILENT_LOG_INTERVAL_MS, "$msg($pkg)") // 采样输出 debug 日志
    }

    /** 包名 → 上次 OCR 预判决策：同一决策重复出现时不再输出日志（§5.63 噪音治理）。 */
    private val lastGateDecision = ConcurrentHashMap<String, SplashGate.Decision>() // 上次 gate 决策

    /** 锁内算出的公开状态（锁外只读使用）。 */
    private data class StatePlan(
        val switched: Boolean,
        val candidates: List<Rule>,
        val inSplashWindow: Boolean,
        val generation: Long,
        val cold: Boolean
    )

    private suspend fun processEvent(
        pkgRaw: String?,
        cls: String?,
        fromWindowState: Boolean,
        trigger: String = if (fromWindowState) "ws" else "content"
    ): EventOutcome? { // 内部：实际处理逻辑
        var pkg = pkgRaw ?: return null // 取事件来源包名（位错时可能被窗口包名改写），无则返回
        val ignoreReason = SkipOrchestrator.ignoreReason(
            pkg, service.packageName, isSystemUi(pkg), whitelist.isWhitelisted(pkg)
        )
        // 输入法/状态栏等临时浮层既不扫描、也不改变"当前前台"（真机：百度输入法事件会重开抖音的开屏窗口）
        if (SplashSession.isTransient(service, pkg)) return null
        // 桌面/白名单/自身虽不扫描，但仍是"前台"：记录下来，回到原应用时才会被识别为重新进入（热启动开屏）
        if (ignoreReason != SkipOrchestrator.IgnoreReason.NONE && fromWindowState) {
            lock.withLock { switchSession(pkg, fromWindowState = true, System.currentTimeMillis()) }
        }
        // 自身窗口/系统 UI/白名单：纯判断，用 Orchestrator 统一短路（R-M11）
        when (ignoreReason) {
            SkipOrchestrator.IgnoreReason.SELF -> { // 本应用自身
                Logger.d("忽略本应用自身窗口事件") // 记录 debug
                return null
            }
            SkipOrchestrator.IgnoreReason.SYSTEM_UI -> { // 系统界面
                Logger.sampled("system_ui:$pkg", 5 * 60 * 1000L, "忽略系统界面 $pkg") // 5 分钟采样
                return null
            }
            SkipOrchestrator.IgnoreReason.WHITELIST -> { // 白名单
                // 白名单应用可能持续产生事件（如 vivo.upslide 5 天 7134 行），按包名 30 秒采样
                Logger.sampled("whitelist:$pkg", SILENT_LOG_INTERVAL_MS, "$pkg 在白名单内，跳过处理")
                return null
            }
            SkipOrchestrator.IgnoreReason.NONE -> Unit // 需要处理
        }
        val now = System.currentTimeMillis() // 当前时间戳
        // 冷启动判定需要在锁外读上一次打开时间（磁盘 IO），避免持锁读盘（R-M5）
        val prevOpen = if (pkg != lastPkg) launchStore.lastOpenAt(pkg) else null // 该包名上一次打开时间
        // 短锁：只做纯内存状态判断与更新；节点匹配/OCR/delay/落盘全部在锁外
        val state = lock.withLock {
            // 只有真的换了应用才重开窗口（不再有"停留 30 秒后换页面 = 重新进入"）
            val switched = switchSession(pkg, fromWindowState, now) // 是否发生前台切换
            if (switched) {
                engine.resetThrottle() // 重置规则引擎节流
                ocr.resetThrottle() // 重置 OCR 按包名节流
                currentLaunchCold = prevOpen == null || (now - prevOpen) > COLD_LAUNCH_THRESHOLD_MS // 冷启动判定
            }
            val candidates = engine.candidates(pkg, cls, now) // 取出候选规则（纯内存）
            val inWindow = SkipOrchestrator.isInSplashWindow(
                now, pkgForegroundAt, skippedThisLaunch, SPLASH_WINDOW_MS
            ) // 是否仍处于开屏窗口
            StatePlan(switched, candidates, inWindow, launchGeneration, currentLaunchCold) // 返回状态快照
        }
        // 锁外：记录本次打开（会写 JSONL），不再阻塞状态锁
        if (state.switched) {
            launchStore.onOpened(resolveAppName(pkg), pkg) // 初始状态"待定"，处理完再归类
            Logger.d("切换到 $pkg") // 记录切换
        }
        if (state.candidates.isEmpty()) { // 无候选（该应用无任何可用规则）
            logSilent(pkg, "无候选规则") // §5.40 C2：采样记录静默路径
            if (state.inSplashWindow) launchStore.markUnknown(pkg, "无候选规则") // 开屏窗口内无规则 → 无法判断
            return null // 无候选直接返回
        }
        // 系统性收敛：关键词规则只在开屏窗口内生效，精确 ID 规则不受时间窗限制（R-M11）
        var effective = SkipOrchestrator.effectiveCandidates(state.candidates, state.inSplashWindow) // 过滤生效规则（位错时可被重算）
        if (effective.isEmpty()) { // 过滤后无候选
            logSilent(pkg, "开屏窗口外丢弃关键词规则") // §5.40 C2：采样记录静默路径
            return null // 直接返回
        }
        val generation = state.generation // 本轮代数快照
        if (newEngine && state.inSplashWindow) { // 新引擎：开屏窗口内交给调度器（读节点树推迟到真正执行扫描时，且只读一次）
            if (state.switched) onNewLaunch(pkg, cls, generation)
            scheduler.request(ScanRequest(pkg, cls, trigger, generation))
            return null
        }

        var root = service.rootInActiveWindow ?: run { // 取当前窗口根节点（var 便于错位重试时替换）
            // 服务重连瞬间可能高频为空，按包名采样避免刷屏
            Logger.sampled("root_null:$pkg", SILENT_LOG_INTERVAL_MS, "rootInActiveWindow 为 null($pkg)")
            return null // 取不到直接返回
        }
        // 关键一致性校验：事件来源包名（快照）必须与"当前活动窗口"的真实包名一致。
        // 服务重连/窗口切换瞬间，event.packageName 可能指向旧窗口，而 rootInActiveWindow 已是新窗口，
        // 二者错位会导致拿旧包名的规则去匹配新窗口的节点树（曾出现：拿微信/李跳跳的事件去匹配
        // 小狐自己界面的"服务已开启，自动跳过广告中"里的"跳过"，误点并卡死 UI）。此处用 root 真实包名兜底，不一致则重试。
        val rootPkg = root.packageName?.toString() // 取活动窗口真实包名
        if (rootPkg != pkg) { // 事件包名与窗口包名不一致
            // 快速连续切换应用时，窗口切换动画期间的短暂错位很常见。参考 GKD 去抖思路：
            // 延迟等待窗口稳定后重取快照再匹配，避免直接丢弃导致漏跳。
            // ColorOS 冷启动动画可能较长，故最多重试 CROSS_WINDOW_RETRY_COUNT 次。
            val staleRoot = root // 暂存旧窗口，重试成功后回收
            var retryRoot: AccessibilityNodeInfo? = null // 重试窗口快照
            var lastRetryPkg: String? = null // 最后一次重试看到的窗口包名（用于日志/接管判定）
            for (attempt in 1..CROSS_WINDOW_RETRY_COUNT) { // 最多重试 N 次
                delay(CROSS_WINDOW_RETRY_MS) // 等待窗口切换动画稳定
                retryRoot?.let { NodeUtils.safeRecycle(it) } // 回收上一轮未采用的快照
                retryRoot = service.rootInActiveWindow // 重取窗口快照
                lastRetryPkg = retryRoot?.packageName?.toString() // 记录本次窗口包名
                // 已稳定到目标应用，或窗口已消失（无需继续等待）都结束重试
                if (lastRetryPkg == pkg || retryRoot == null) break // 结束重试
            }
            if (retryRoot == null || lastRetryPkg == null) { // 窗口已消失
                NodeUtils.safeRecycle(staleRoot) // 回收旧窗口
                Logger.sampled("mismatch_null:$pkg", SILENT_LOG_INTERVAL_MS, "窗口已消失，跳过事件 $pkg") // 采样
                return null // 无窗口可操作
            }
            if (lastRetryPkg == pkg) { // 重试成功，窗口已稳定到目标应用
                NodeUtils.safeRecycle(staleRoot) // 回收旧窗口，避免泄漏
                root = retryRoot // 用新窗口继续匹配
            } else {
                // 重试后仍错位：旧实现直接丢弃（5 天 4202 次），但此时窗口真实存在，只是事件包名滞后。
                // 改以窗口包名为权威继续处理，避免把"切换瞬间的最后一个事件"整轮丢掉造成漏跳；
                // 系统 UI/白名单仍按原护栏放弃，防误点语义不变。
                val windowPkg = lastRetryPkg // 真实前台包名
                val ignore = SkipOrchestrator.ignoreReason(
                    windowPkg, service.packageName, isSystemUi(windowPkg), whitelist.isWhitelisted(windowPkg)
                ) // 复核接管目标的护栏
                if (ignore != SkipOrchestrator.IgnoreReason.NONE) { // 接管目标本身应忽略
                    NodeUtils.safeRecycle(staleRoot) // 回收旧窗口
                    NodeUtils.safeRecycle(retryRoot) // 回收重试窗口
                    Logger.sampled(
                        "mismatch_ignore:$windowPkg",
                        SILENT_LOG_INTERVAL_MS,
                        "位错目标 $windowPkg 属系统/白名单/自身，放弃"
                    ) // 采样记录
                    return null // 保持防误点
                }
                // 候选必须按真实窗口包名重取：旧包名的规则不能用于匹配新窗口的节点树
                val adopted = SkipOrchestrator.effectiveCandidates(
                    engine.candidates(windowPkg, cls, now), state.inSplashWindow
                ) // 接管后的生效规则
                if (adopted.isEmpty()) { // 接管目标无生效规则
                    NodeUtils.safeRecycle(staleRoot) // 回收旧窗口
                    NodeUtils.safeRecycle(retryRoot) // 回收重试窗口
                    Logger.sampled(
                        "mismatch_empty:$windowPkg",
                        SILENT_LOG_INTERVAL_MS,
                        "位错目标 $windowPkg 无生效规则，放弃"
                    ) // 采样记录
                    return null // 不处理
                }
                Logger.sampled(
                    "mismatch:$pkg->$windowPkg",
                    SILENT_LOG_INTERVAL_MS,
                    "事件包名 $pkg 与窗口 $windowPkg 错位，以窗口包名为准继续处理"
                ) // 采样记录（位错高频，不能逐条打）
                NodeUtils.safeRecycle(staleRoot) // 回收旧窗口
                pkg = windowPkg // 以窗口包名为权威
                root = retryRoot // 使用真实窗口节点树
                effective = adopted // 同步更新生效规则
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
                if (generation != launchGeneration) { // 本轮快照已被新的前台切换取代
                    Logger.d("命中 ${rule.id} 但前台代数已变化，放弃执行") // 记录放弃原因
                    hits.forEach(NodeUtils::safeRecycle) // 回收全部命中节点
                    return null // 不再点击旧前台
                }
                // 先提取命中文本（节点稍后会被 recycle）
                val matchedText = (hits.first().text ?: hits.first().contentDescription)?.toString() // 取首个命中文本/描述
                try { // 保证 hits 在 finally 中被回收
                    val ok = executeHits(pkg, rule, hits) // 执行规则动作（§5.42 多候选逐个点击）
                    if (ok) { // 执行成功
                        onSkipSucceeded(pkg, rule, matchedText, generation) // 记录跳过成功（内部提交节流+状态）
                        return null // 已跳过，无需 OCR（复扫由 handle 按 skippedThisLaunch 判断，不会排程）
                    }
                } finally {
                    hits.forEach(NodeUtils::safeRecycle) // 回收全部命中节点
                }
            }
            // 节点匹配真实执行过（nodeRules 非空）且全部未命中 → 先判定控件树广告信号，
            // 有 OCR 候选则把信号带给锁外 OCR 后再定结论；否则直接按信号归类（§5.36 / B2 统计口径）。
            val ocrEnabled = ocrEnabledFlow.value // 读内存快照（不再锁内 first() 读 DataStore）
            val ocrCandidates = if (ocrEnabled) {
                effective.filter { it.match.type == MatchType.OCR } // 取 OCR 类型候选（同样受开屏窗口收敛）
            } else {
                emptyList()
            }
            // 一次遍历同时得到广告信号与开屏结构特征，避免为 OCR 预判再走一遍控件树
            val summary = if (nodeRules.isNotEmpty() || ocrCandidates.isNotEmpty()) {
                NodeUtils.summary(root)
            } else {
                null
            }
            val adSignal = if (nodeRules.isNotEmpty() && summary != null) {
                AdSignalDetector.detect(summary.texts)
            } else {
                AdSignalDetector.Signal.UNKNOWN
            }

            if (ocrCandidates.isNotEmpty() && summary != null) { // 有 OCR 候选：先用结构特征预判是否值得 OCR
                val gate = SplashGate.decide(summary.nodeCount, summary.clickableCount, summary.hasWebView)
                // 只在决策变化时输出：5 天 8607 行 ocr_gate 中 7791 行是同一包名的重复 SKIP，
                // 逐条打印既无信息量又淹没真正有价值的决策切换
                if (lastGateDecision.put(pkg, gate) != gate) {
                    Logger.event(
                        Logger.Level.D,
                        "ocr_gate",
                        "pkg" to pkg,
                        "nodes" to summary.nodeCount,
                        "clickable" to summary.clickableCount,
                        "webview" to summary.hasWebView,
                        "decision" to gate.name
                    ) // 决策切换才输出，可聚合统计
                }
                val ocrPlan = SkipOrchestrator.ocrPlan(gate) // 纯逻辑把 gate 映射为 OCR 档位（R-M11）
                if (ocrPlan == SkipOrchestrator.OcrPlan.NONE) { // 内容密集/无可点击控件：不做 OCR
                    if (nodeRules.isNotEmpty()) classifyLaunch(pkg, adSignal, "开屏窗口内控件树未匹配到跳过文字")
                    return null
                }
                // 只有 FULL_SCREEN 才允许全屏；CORNER_ONLY 只截角部小图
                return EventOutcome(
                    ocrCandidates,
                    adSignal,
                    allowFullScreen = ocrPlan == SkipOrchestrator.OcrPlan.FULL_SCREEN,
                    generation = generation,
                    cold = state.cold
                )
            }
            if (nodeRules.isNotEmpty()) { // 真实执行过控件树匹配且未命中 → 按信号归类
                classifyLaunch(pkg, adSignal, "开屏窗口内控件树未匹配到跳过文字") // 有广告特征才记"未跳过"
            }
            return null // 无需 OCR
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
        if (SkipOrchestrator.attemptMode(hits.size) == SkipOrchestrator.AttemptMode.SINGLE) { // 0/1 个候选
            return executor.execute(rule.action, node = hits.firstOrNull()) // 直接执行（与旧逻辑等价）
        }
        var lastOk = false // 最后一次点击手势是否发出（用于全候选用尽时的返回值）
        for (index in hits.indices) { // 逐个候选尝试
            val ok = executor.execute(rule.action, node = hits[index]) // 执行当前候选动作
            if (ok) lastOk = true // 手势已发出，记录
            if (!ok) continue // 手势发出失败（如节点失效），直接试下一个候选
            if (!SkipOrchestrator.shouldVerifyAfterClick(index, hits.size)) break // 最后一个候选：点击发出即结束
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
        val generation = launchGeneration // 排程时的前台代数：复扫只对"同一次前台"有效
        scope.launch { // 服务作用域协程，服务销毁时自动取消
            try { // 保证标记一定被释放
                delay(RESCAN_DELAY_MS) // 等待广告加载/渲染（实测广告常延迟 3-4 秒出现）
                // 审查 P0-#1：旧实现不校验包名就直接 handle，用户切走后会把旧包当"新切换"，
                // 重置开屏窗口、作废新前台在途 OCR、写入幻影打开记录。代数 + 包名双重校验。
                if (generation != launchGeneration || pkg != lastPkg) { // 前台已切换
                    Logger.sampled(
                        "rescan:$pkg",
                        SILENT_LOG_INTERVAL_MS,
                        "复扫取消：前台已切换（排程 $pkg → 当前 $lastPkg）"
                    )
                    return@launch // 不处理旧包
                }
                Logger.sampled("rescan:$pkg", SILENT_LOG_INTERVAL_MS, "开屏复扫 $pkg") // 采样记录复扫链
                handle(pkg, cls, trigger = "rescan") // 复用完整处理链路（自我短路/系统UI排除/白名单/一致性校验等全部护栏）
            } catch (ce: CancellationException) { // 协程取消（服务销毁）
                throw ce // 正常取消向上重抛，不吞取消语义
            } catch (t: Throwable) { // 审查 P0-#2：handle 抛出的任何异常都不能变成未捕获协程异常
                Logger.w("开屏复扫异常（已兜底，不影响后续事件）", t) // 兜底记录
            } finally {
                rescanPending.set(false) // 释放防重入标记，允许下一次排程
            }
        }
    }

    private suspend fun onSkipSucceeded(
        pkg: String,
        rule: Rule,
        matchedText: String?,
        generation: Long
    ) { // 内部：跳过成功后处理
        // 只在短锁内提交"已跳过"标记与节流时间；计数/历史/打开记录落盘全部移到锁外（R-M5）
        val committed = lock.withLock {
            if (generation != launchGeneration) { // 旧前台的迟到结果
                false // 不提交
            } else {
                session.markSkipped() // 本次进入已成功跳过：关闭通用兜底，避免随后在首页/信息流误点
                engine.markTriggered(rule.id, System.currentTimeMillis()) // 规则节流（仅内存）
                true
            }
        }
        if (!committed) { // 前台已切换：旧前台的"已跳过"标记不能回写新前台，但这次点击确实发生了
            Logger.i("跳过结果属于已切走的前台（generation=$generation），只记录结果、不回写本次前台状态")
        }
        // 计数/历史/打开记录是"动作事实"，与前台代数无关：任何提前 return 都会造成
        // "广告确实被跳过，但累计跳过为 0、历史与开屏记录缺失"（R8/混淆无关，纯逻辑丢弃）
        settings.incrementTotalSkip() // 累计跳过计数（锁外 DataStore 写）
        history.record(resolveAppName(pkg), rule, rule.action.type, matchedText, pkg) // 写入历史记录（锁外 JSONL 写）
        launchStore.markSkipped(pkg, resolveAppName(pkg)) // 升级打开记录；缺记录时补写，保证可追溯
        val enableNoti = skipNotiEnabledFlow.value // 读内存快照（通知开关）
        if (enableNoti) { // 通知开启
            SkipNotifier.notify(service, rule.name) // 发送跳过通知
        }
    }

    /** 解析包名对应的应用名（带缓存，查不到时回退包名）。 */
    private fun resolveAppName(pkg: String): String = AppLabelResolver.resolve(service.packageManager, pkg, appLabelCache) // 复用公共应用名解析器（§5.51）
}
