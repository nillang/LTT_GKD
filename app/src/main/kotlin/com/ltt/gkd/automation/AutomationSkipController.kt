package com.ltt.gkd.automation

import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.ltt.gkd.accessibility.SkipNotifier
import com.ltt.gkd.accessibility.SplashSession
import com.ltt.gkd.accessibility.SkipOrchestrator
import com.ltt.gkd.data.app.WhitelistStore
import com.ltt.gkd.data.history.SkipHistoryStore
import com.ltt.gkd.data.launch.AppLaunchStore
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.data.rule.ActionType
import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleEngine
import com.ltt.gkd.data.rule.RuleRepository
import com.ltt.gkd.data.rule.TextMatchGuard
import com.ltt.gkd.gesture.GestureBounds
import com.ltt.gkd.service.SkipAccessibilityService
import com.ltt.gkd.util.AppLabelResolver
import com.ltt.gkd.util.Logger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * S4：无无障碍期间的跳过决策器（UiAutomation 快照通道）。
 *
 * 与 [com.ltt.gkd.accessibility.WindowEventProcessor] 的关系：
 * - 决策护栏复用同一套纯逻辑（[SkipOrchestrator]、[GestureBounds]、[SnapshotMatcher]）；
 * - 但节点获取/点击走特权侧快照 RPC，且**不接 OCR**（UiAutomation 无截图能力时不引入新方案）；
 * - **只在无障碍实例为 null 时处理事件**，两条通道互斥，避免重复点击。
 *
 * 该控制器默认不激活（设置开关默认关闭），激活/停用由 [AutomationCoordinator] 编排。
 */
class AutomationSkipController(
    private val context: Context,
    private val repo: RuleRepository,
    private val whitelist: WhitelistStore,
    private val history: SkipHistoryStore,
    private val launchStore: AppLaunchStore,
    private val settings: SettingsStore
) {

    companion object {
        /** 开屏窗口时长（与无障碍主链路一致）。 */
        private const val SPLASH_WINDOW_MS = 6000L
        /** contentChanged 事件按包名节流（与主链路一致，避免高频事件唤醒）。 */
        private const val CONTENT_THROTTLE_MS = 300L
        /** 开屏复扫延迟（与主链路一致：广告常在 3~4 秒后才渲染完成）。 */
        private const val RESCAN_DELAY_MS = 1200L
        /** 多候选点击后的验证等待（与主链路一致）。 */
        private const val CANDIDATE_VERIFY_DELAY_MS = 600L
        /** 静默路径采样日志间隔。 */
        private const val SILENT_LOG_INTERVAL_MS = 30_000L
    }

    private val engine = RuleEngine(repo.rules)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val processMutex = Mutex()

    /** 包名 → 上次处理 contentChanged 的时间戳。 */
    private val contentThrottleAt = ConcurrentHashMap<String, Long>()
    /** 包名 → 应用名缓存。 */
    private val appLabelCache = ConcurrentHashMap<String, String>()

    @Volatile private var active = false
    /**
     * 开屏会话：新版开屏判定下与无障碍通道共用进程级会话（S4 接手不再重开窗口），
     * 旧版每次激活各自一份（与原实现一致）。在 [activate] 时按开关选择。
     */
    @Volatile private var session = SplashSession(SPLASH_WINDOW_MS)
    @Volatile private var newSplashLogic = false
    private val lastPkg get() = session.currentPkg
    private val pkgForegroundAt get() = session.foregroundAt
    private val skippedThisLaunch get() = session.skipped

    /** 激活代数：停用/重新激活后，旧的复扫任务自动失效。 */
    @Volatile private var generation = 0L

    private val rescanPending = AtomicBoolean(false)

    /** 本次激活后是否已记录过首条事件（验收观测用，避免逐事件打日志）。 */
    @Volatile private var firstEventLogged = false

    /** 本次激活后是否已记录过首份快照（验收观测用）。 */
    @Volatile private var firstSnapshotLogged = false

    /** 当前是否已激活（供编排层/日志查询）。 */
    val isActive: Boolean get() = active

    /** 激活通道：重置开屏状态，后续事件开始参与决策。 */
    fun activate() {
        if (active) return
        generation++
        newSplashLogic = TextMatchGuard.newSplashLogic
        session = if (newSplashLogic) SplashSession.shared else SplashSession(SPLASH_WINDOW_MS)
        contentThrottleAt.clear()
        engine.resetThrottle()
        active = true
        firstEventLogged = false
        firstSnapshotLogged = false
        Logger.i("event=automation_activate")
    }

    /** 停用通道：立即停止处理并让在途复扫失效。 */
    fun deactivate() {
        if (!active) return
        active = false
        generation++
        rescanPending.set(false)
        Logger.i("event=automation_deactivate")
    }

    /** 当前是否允许 automation 通道执行动作（开关激活 + 无障碍仍未恢复，双通道互斥）。 */
    private fun canAct(): Boolean = active && SkipAccessibilityService.instance == null

    /**
     * 接收特权侧事件（binder 线程调用）。
     *
     * 高频事件在入口就做系统 UI/白名单/节流短路，只有真正需要处理的事件才切协程。
     */
    fun onEvent(event: AutomationEvent) {
        if (!canAct()) return
        if (!firstEventLogged) {
            firstEventLogged = true
            Logger.i("event=automation_first_event pkg=${event.pkg} type=${event.eventType}")
        }
        val pkg = event.pkg
        if (pkg.isEmpty()) return
        val ignoreReason = SkipOrchestrator.ignoreReason(
            pkg, context.packageName, SkipOrchestrator.isSystemUi(pkg), whitelist.isWhitelisted(pkg)
        )
        if (newSplashLogic) {
            // 与主通道一致：临时浮层不改变前台；桌面/白名单/自身记为前台，回到原应用才算重新进入
            if (SplashSession.isTransient(context, pkg)) return
            if (ignoreReason != SkipOrchestrator.IgnoreReason.NONE &&
                event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            ) {
                session.onEvent(pkg, fromWindowState = true, transient = false, now = System.currentTimeMillis())
            }
        }
        when (ignoreReason) {
            SkipOrchestrator.IgnoreReason.SELF -> return
            SkipOrchestrator.IgnoreReason.SYSTEM_UI -> return
            SkipOrchestrator.IgnoreReason.WHITELIST -> return
            SkipOrchestrator.IgnoreReason.NONE -> Unit
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            val now = SystemClock.elapsedRealtime()
            val last = contentThrottleAt[pkg] ?: 0L
            if (now - last < CONTENT_THROTTLE_MS) return
            contentThrottleAt[pkg] = now
        }
        val fromWindowState = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        scope.launch {
            if (!processMutex.tryLock()) {
                Logger.sampled("automation_busy:$pkg", SILENT_LOG_INTERVAL_MS, "automation 事件处理中，丢弃并发事件($pkg)")
                return@launch
            }
            try {
                process(pkg, event.cls, fromWindowState)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Logger.w("automation 事件处理异常（已兜底）", t)
            } finally {
                processMutex.unlock()
            }
        }
    }

    /** 一轮完整处理：状态更新 → 规则筛选 → 快照匹配 → 点击 → 复盘/复扫。 */
    private suspend fun process(pkg: String, cls: String?, fromWindowState: Boolean) {
        if (!canAct()) {
            if (active) Logger.i("event=automation_yield reason=a11y_restored")
            return
        }
        val now = System.currentTimeMillis()
        if (newSplashLogic) {
            // 新版：只有真的换了应用才重开窗口
            val from = lastPkg
            if (session.onEvent(pkg, fromWindowState, transient = false, now = now)) {
                engine.resetThrottle()
                contentThrottleAt.clear()
                launchStore.onOpened(resolveAppName(pkg), pkg)
                Logger.i("event=splash_switch channel=s4 pkg=$pkg from=${from ?: "none"} ws=$fromWindowState")
            }
        } else if (pkg != lastPkg) {
            engine.resetThrottle()
            session.restart(pkg, now)
            contentThrottleAt.clear()
            launchStore.onOpened(resolveAppName(pkg), pkg)
            Logger.d("automation 切换到 $pkg")
        } else if (fromWindowState && now - pkgForegroundAt > 30_000L) {
            // 息屏/锁屏后回到前台：与主链路 §5.41 一致，重新进入开屏窗口
            engine.resetThrottle()
            session.restart(pkg, now)
            Logger.i("automation 空闲重入 $pkg，重置开屏检测")
        }
        val inWindow = now - pkgForegroundAt <= SPLASH_WINDOW_MS && !skippedThisLaunch
        val candidates = engine.candidates(pkg, cls, now)
        if (candidates.isEmpty()) {
            Logger.sampled("automation_no_rule:$pkg", SILENT_LOG_INTERVAL_MS, "automation 无候选规则($pkg)")
            return
        }
        val effective = SkipOrchestrator.effectiveCandidates(candidates, inWindow)
        if (effective.isEmpty()) return
        val snapshot = AutomationBridge.snapshot()
        if (snapshot == null) {
            Logger.sampled("automation_snap_null:$pkg", SILENT_LOG_INTERVAL_MS, "automation 快照为空($pkg)")
            maybeRescan(pkg, cls, inWindow)
            return
        }
        if (snapshot.pkg != pkg) {
            // 事件包名与窗口包名错位：不猜测，直接放弃本轮，防跨窗口误点
            Logger.sampled(
                "automation_pkg_mismatch:$pkg",
                SILENT_LOG_INTERVAL_MS,
                "automation 事件包名 $pkg 与窗口 ${snapshot.pkg} 不一致，放弃"
            )
            return
        }
        if (!firstSnapshotLogged) {
            firstSnapshotLogged = true
            Logger.i(
                "event=automation_first_snapshot pkg=${snapshot.pkg} nodes=${snapshot.nodes.size} " +
                    "size=${snapshot.width}x${snapshot.height}"
            )
        }
        val nodeRules = effective.filter { it.match.type != MatchType.OCR }
        for (rule in nodeRules) {
            val hits = SnapshotMatcher.matchAll(snapshot, rule)
            if (hits.isEmpty()) continue
            Logger.i("automation 命中规则 ${rule.id} (${rule.name})，候选 ${hits.size} 个")
            if (execute(pkg, rule, hits, snapshot)) {
                commitSkip(pkg, rule, hits.first().text ?: hits.first().desc)
                return
            }
        }
        maybeRescan(pkg, cls, inWindow)
    }

    /**
     * 执行规则动作（多候选逐个尝试 + 点击后复查）。
     *
     * 与主链路 §5.42 同策略：多候选时点一个等 600ms 看规则是否仍命中，
     * 不复命中视为点击生效；单候选只点一次，不引入额外延迟。
     */
    private suspend fun execute(
        pkg: String,
        rule: Rule,
        hits: List<AutomationNode>,
        snapshot: AutomationSnapshot
    ): Boolean {
        if (rule.action.delayMs > 0) delay(rule.action.delayMs)
        var currentSnapshot = snapshot // 最新快照（验证后会替换，宽度/高度同步更新）
        var candidates = hits // 当前待尝试候选
        var lastOk = false
        var attempt = 0
        val maxAttempts = hits.size
        while (attempt < maxAttempts) {
            // 每轮点击前复核：执行期间 a11y 可能已恢复（编排解绑是异步的），必须立即停手
            if (!canAct()) return lastOk
            val node = candidates.firstOrNull() ?: return lastOk
            candidates = candidates.drop(1)
            attempt++
            // 大尺寸目标视为卡片/容器，点击会跳页（与无障碍通道 GestureSimulator 同护栏）
            if (GestureBounds.tooLarge(node.width, node.height, currentSnapshot.width, currentSnapshot.height)) {
                Logger.d("automation 候选过大（${node.width}x${node.height}），跳过")
                continue
            }
            val ok = when (rule.action.type) {
                ActionType.CLICK_NODE -> AutomationBridge.clickNode(node.index) || tapNode(node, currentSnapshot)
                ActionType.CLICK_COORD, ActionType.GESTURE_TAP -> tapNode(node, currentSnapshot)
                ActionType.BACK -> AutomationBridge.back()
            }
            if (!ok) continue
            lastOk = true
            if (attempt >= maxAttempts) break // 最后一次尝试：点击发出即结束
            delay(CANDIDATE_VERIFY_DELAY_MS)
            val verify = AutomationBridge.snapshot()
            if (verify == null || verify.pkg != pkg) return true // 窗口已切走/不可判，视为生效，避免连点
            val rehits = SnapshotMatcher.matchAll(verify, rule)
            if (rehits.isEmpty()) {
                Logger.i("automation 候选 $attempt/$maxAttempts 已生效，广告关闭")
                return true
            }
            Logger.i("automation 候选 $attempt/$maxAttempts 未生效，尝试下一候选")
            // 验证快照已替换特权侧节点表：后续点击必须使用新下标，不能复用旧 hits
            currentSnapshot = verify
            candidates = rehits
        }
        return lastOk
    }

    /** 坐标点击（校验屏幕范围，防负坐标/越界注入）。 */
    private suspend fun tapNode(node: AutomationNode, snapshot: AutomationSnapshot): Boolean {
        val x = node.centerX
        val y = node.centerY
        if (!GestureBounds.isInside(x.toFloat(), y.toFloat(), snapshot.width, snapshot.height)) {
            Logger.d("automation 候选坐标越界 ($x,$y)/(${snapshot.width}x${snapshot.height})")
            return false
        }
        return AutomationBridge.tap(x, y)
    }

    /** 提交一次成功跳过：计数/历史/打开记录与主链路同口径。 */
    private suspend fun commitSkip(pkg: String, rule: Rule, matchedText: String?) {
        session.markSkipped()
        engine.markTriggered(rule.id, System.currentTimeMillis())
        settings.incrementTotalSkip()
        history.record(resolveAppName(pkg), rule, rule.action.type, matchedText, pkg)
        launchStore.markSkipped(pkg, resolveAppName(pkg))
        if (settings.skipNotificationEnabled.first()) {
            SkipNotifier.notify(context, rule.name)
        }
        Logger.i("event=automation_skip pkg=$pkg rule=${rule.id} text=$matchedText")
    }

    /** 开屏窗口内未跳过时排程一次延迟复扫（防重入，复用同一处理链路）。 */
    private fun maybeRescan(pkg: String, cls: String?, inWindow: Boolean) {
        if (!canAct() || !inWindow || skippedThisLaunch) return
        if (!rescanPending.compareAndSet(false, true)) return
        val gen = generation
        scope.launch {
            try {
                delay(RESCAN_DELAY_MS)
                if (gen != generation || !canAct() || pkg != lastPkg) return@launch
                processMutex.withLock { process(pkg, cls, false) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Logger.w("automation 复扫异常（已兜底）", t)
            } finally {
                rescanPending.set(false)
            }
        }
    }

    /** 解析包名对应应用名（带缓存，查不到回退包名）。 */
    private fun resolveAppName(pkg: String): String =
        AppLabelResolver.resolve(context.packageManager, pkg, appLabelCache)
}
