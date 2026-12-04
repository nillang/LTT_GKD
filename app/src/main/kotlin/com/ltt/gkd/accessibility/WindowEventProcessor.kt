package com.ltt.gkd.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import com.ltt.gkd.accessibility.scan.BudgetedDfs
import com.ltt.gkd.accessibility.scan.FastQuery
import com.ltt.gkd.accessibility.scan.MissDumpRecorder
import com.ltt.gkd.accessibility.scan.ScanOutcome
import com.ltt.gkd.accessibility.scan.ScanRequest
import com.ltt.gkd.accessibility.scan.ScanScheduler
import com.ltt.gkd.accessibility.scan.SkipScanner
import com.ltt.gkd.action.ActionExecutor
import com.ltt.gkd.data.app.WhitelistStore
import com.ltt.gkd.data.history.SkipHistoryStore
import com.ltt.gkd.data.launch.AppLaunchStore
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleEngine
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

/**
 * 窗口事件处理器（2026-12-04 精简：旧引擎、OCR、多候选验证已归档至 archive/legacy-engine-ocr-s4-2026-12-04.zip）。
 *
 * - 事件只更新开屏会话（[SplashSession]）并提交扫描请求，不在事件线程读节点树；
 * - 开屏窗口内：[ScanScheduler] 合并请求 + 开屏节拍，[SkipScanner] 单轮扫描（快速查询、三类候选、二次机会）；
 * - 开屏窗口外：只执行精确 ID 规则（订阅规则可能有，避免应用内页误点）。
 */
class WindowEventProcessor(
    private val service: AccessibilityService,
    private val engine: RuleEngine,
    private val executor: ActionExecutor,
    private val settings: SettingsStore,
    private val whitelist: WhitelistStore,
    private val history: SkipHistoryStore,
    private val launchStore: AppLaunchStore,
    private val scope: CoroutineScope
) {
    /** 跳过通知开关快照（常驻收集，事件处理读内存）。 */
    private val skipNotiEnabledFlow: StateFlow<Boolean> = settings.skipNotificationEnabled
        .stateIn(scope, SharingStarted.Eagerly, false)

    private val lock = Mutex() // 只保护会话状态读写，扫描/点击/落盘都在锁外

    /** 开屏会话：进程级共享，无障碍重连不归零。 */
    private val session = SplashSession.shared
    private val scanner by lazy { SkipScanner(service, executor, GestureSimulator(service)) }
    private val scheduler by lazy { ScanScheduler(scope, { launchGeneration }) { r -> runScan(r) } }
    private val missDump by lazy {
        MissDumpRecorder(
            service.getSharedPreferences(MissDumpRecorder.PREFS_NAME, android.content.Context.MODE_PRIVATE),
            System::currentTimeMillis
        )
    }
    private val keyguard by lazy { service.getSystemService(KeyguardManager::class.java) }

    /** 前台切换代数：点击结果提交前校验，防止旧前台的结果写到新一次启动上。 */
    private val launchGeneration get() = session.generation

    private val appLabelCache = ConcurrentHashMap<String, String>()
    private val scanSkipLoggedAt = ConcurrentHashMap<String, Long>()

    companion object {
        private const val SPLASH_WINDOW_MS = SplashSession.SPLASH_WINDOW_MS
        /** 窗口结束检查在窗口关闭后再等的时长（让最后一轮扫描先完成）。 */
        private const val WINDOW_END_GRACE_MS = 50L
        /** 安静返回点的采样间隔：同一原因 + 包名 30 秒最多一条。 */
        private const val SILENT_LOG_INTERVAL_MS = 30_000L
    }

    /**
     * 处理一次窗口事件（入口）。
     *
     * @param fromWindowState 是否由 TYPE_WINDOW_STATE_CHANGED 触发（只有窗口切换才可能开启新的开屏窗口）
     */
    suspend fun handle(
        pkgRaw: String?,
        cls: String?,
        fromWindowState: Boolean = false,
        trigger: String = if (fromWindowState) "ws" else "content"
    ) {
        val pkg = pkgRaw ?: return
        // 解锁重入：锁屏界面本身会产生窗口事件，不依赖 ColorOS 会拦截的亮屏广播（2026-12-04 审查）
        // 只在窗口切换事件上查询（低频），内容变化事件不查
        val locked = fromWindowState && runCatching { keyguard?.isKeyguardLocked == true }.getOrDefault(false)
        if (fromWindowState) session.noteKeyguard(locked)
        // 输入法/状态栏等临时浮层既不扫描、也不改变"当前前台"（真机：百度输入法事件会重开抖音的开屏窗口）
        if (SplashSession.isTransient(service, pkg)) return
        if (fromWindowState && session.consumeUnlock(locked)) Logger.i("event=splash_unlock_reentry pkg=$pkg")
        val ignore = SkipOrchestrator.ignoreReason(
            pkg, service.packageName, SkipOrchestrator.isSystemUi(pkg), whitelist.isWhitelisted(pkg)
        )
        if (ignore != SkipOrchestrator.IgnoreReason.NONE) {
            // 桌面/白名单/自身虽不扫描，但仍是"前台"：回到原应用时才会被识别为重新进入（热启动开屏）
            if (fromWindowState) lock.withLock { switchSession(pkg, fromWindowState = true, System.currentTimeMillis()) }
            return
        }
        val now = System.currentTimeMillis()
        val state = lock.withLock {
            val switched = switchSession(pkg, fromWindowState, now)
            if (switched) engine.resetThrottle()
            StatePlan(
                switched = switched,
                candidates = engine.candidates(pkg, cls, now),
                inSplashWindow = SkipOrchestrator.isInSplashWindow(now, session.foregroundAt, session.skipped, SPLASH_WINDOW_MS),
                generation = launchGeneration
            )
        }
        if (state.switched) {
            launchStore.onOpened(resolveAppName(pkg), pkg) // 初始状态"待定"，窗口结束时再归类
            // 审查：切换必须开启开屏流程，不能依赖本事件有候选规则（服务刚重连规则未就绪时会漏掉节拍与状态重置）
            onNewLaunch(pkg, cls, state.generation)
        }
        if (state.inSplashWindow) {
            scheduler.request(ScanRequest(pkg, cls, trigger, state.generation))
            return
        }
        val idRules = SkipOrchestrator.effectiveCandidates(state.candidates, inSplashWindow = false)
        if (idRules.isNotEmpty()) runIdRules(pkg, idRules, state.generation)
    }

    private data class StatePlan(
        val switched: Boolean,
        val candidates: List<Rule>,
        val inSplashWindow: Boolean,
        val generation: Long
    )

    /** 屏幕亮起/解锁广播：下次事件视为重新进入（与 [SplashSession.consumeUnlock] 互为补充）。 */
    suspend fun onScreenOn() {
        lock.withLock {
            session.onScreenOn()
            engine.resetThrottle()
            Logger.i("屏幕亮起/解锁，已重置开屏检测")
        }
    }

    /** 一次新的开屏开始：清扫描状态、排开屏节拍、排窗口结束检查。 */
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

    /** 执行一轮扫描（调度器串行调用）；调度器吞掉异常，这里必须留痕。 */
    private suspend fun runScan(r: ScanRequest) = try {
        runScanInner(r)
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Logger.w("event=splash_scan_error pkg=${r.pkg}", t)
    }

    /** 安静返回点按"原因 + 包名"采样记录（Logger.sampled 只在 verbose 输出，正式版需要 I 级）。 */
    private fun scanSkip(pkg: String, why: String) {
        val key = "$why:$pkg"
        val now = System.currentTimeMillis()
        val last = scanSkipLoggedAt[key]
        if (last != null && now - last < SILENT_LOG_INTERVAL_MS) return
        scanSkipLoggedAt[key] = now
        Logger.i("event=splash_scan_skip pkg=$pkg why=$why")
    }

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

    /**
     * 开屏窗口外：只执行精确 ID 规则（短 ID 补全为"包名:id/短名"后直接查询，不做全树遍历）。
     * 点击前确认前台仍是目标应用，结果按代数提交。
     */
    private suspend fun runIdRules(pkg: String, rules: List<Rule>, generation: Long) {
        val root = service.rootInActiveWindow ?: return
        try {
            if (root.packageName?.toString() != pkg) return
            for (rule in rules) {
                if (rule.match.type != MatchType.ID) continue
                val hits = FastQuery.byViewIds(root, FastQuery.fullViewIds(pkg, rule.match.ids))
                try {
                    val hit = hits.firstOrNull { it.view.visible } ?: continue
                    if (generation != launchGeneration) return
                    if (executor.execute(rule.action, hit.node)) {
                        onSkipSucceeded(pkg, rule, hit.view.text ?: hit.view.desc, generation)
                        return
                    }
                } finally {
                    hits.forEach { NodeUtils.safeRecycle(it.node) }
                }
            }
        } finally {
            NodeUtils.safeRecycle(root)
        }
    }

    /** 开屏窗口结束仍未跳过——归类本次打开，必要时记录漏跳现场。 */
    private fun onWindowEnd(pkg: String) {
        val root = service.rootInActiveWindow ?: return
        try {
            if (root.packageName?.toString() != pkg) return
            val ad = scanner.sawAdSignal || FastQuery.anyText(root, SkipScanner.AD_KEYWORDS)
            if (ad) launchStore.markNotSkipped(pkg, "开屏窗口内未找到可安全点击的跳过按钮") else launchStore.markNoAd(pkg)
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

    /** 开屏会话切换（调用方须持有 [lock]）；切换时记一条 I 级日志，便于核对每次窗口为何重开。 */
    private fun switchSession(pkg: String, fromWindowState: Boolean, now: Long): Boolean {
        val from = session.currentPkg
        val switched = session.onEvent(pkg, fromWindowState, transient = false, now = now)
        if (switched) Logger.i("event=splash_switch pkg=$pkg from=${from ?: "none"} ws=$fromWindowState")
        return switched
    }

    private suspend fun onSkipSucceeded(pkg: String, rule: Rule, matchedText: String?, generation: Long) {
        // 只在短锁内提交"已跳过"标记与节流时间；计数/历史/打开记录落盘在锁外
        val committed = lock.withLock {
            if (generation != launchGeneration) {
                false
            } else {
                session.markSkipped() // 本次进入已跳过：关闭开屏窗口，避免随后在首页误点
                engine.markTriggered(rule.id, System.currentTimeMillis())
                true
            }
        }
        if (!committed) Logger.i("跳过结果属于已切走的前台（generation=$generation），只记录结果、不回写本次前台状态")
        // 计数/历史/打开记录是"动作事实"，与前台代数无关
        settings.incrementTotalSkip()
        history.record(resolveAppName(pkg), rule, rule.action.type, matchedText, pkg)
        launchStore.markSkipped(pkg, resolveAppName(pkg))
        if (skipNotiEnabledFlow.value) SkipNotifier.notify(service, rule.name)
    }

    private fun resolveAppName(pkg: String): String = AppLabelResolver.resolve(service.packageManager, pkg, appLabelCache)
}
