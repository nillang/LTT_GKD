package com.ltt.gkd.notification.service

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import android.service.notification.StatusBarNotification
import com.ltt.gkd.App
import com.ltt.gkd.notification.data.NotificationActionType
import com.ltt.gkd.notification.data.NotificationRecord
import com.ltt.gkd.notification.data.NotificationRule
import com.ltt.gkd.notification.data.NotificationStore
import com.ltt.gkd.notification.engine.IncomingNotification
import com.ltt.gkd.notification.engine.NotificationFilterEngine
import com.ltt.gkd.util.AppLabelResolver
import com.ltt.gkd.notification.health.ListenerHealthCoordinator
import com.ltt.gkd.util.Logger
import com.ltt.gkd.service.ServiceWatchdog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import java.util.concurrent.ConcurrentHashMap

/**
 * 通知监听服务（§10.4 任务③，对应广告跳过的 SkipAccessibilityService）。
 *
 * 生命周期由系统管理：用户在"设置 → 通知使用权限"授权后，系统绑定本服务；
 * ColorOS 同样可能在夜间/深度省电时解绑（与无障碍服务同款问题，看门狗扩展见任务⑦）。
 *
 * 处理链路（onNotificationPosted）：
 * 自我短路（小狐自身通知）→ 总开关检查 → 规则引擎匹配 → 动作执行 → 历史落库。
 *
 * 隐私红线（§10.3）：Logger 绝不输出通知标题/正文，只记包名+渠道+动作；
 * 通知内容仅进入本地 NotificationStore（私有目录 JSONL，清理即删）。
 *
 * 落库决策（§5.45，2026-10-10 修订）：规则命中的通知落库（SILENCED/DISMISSED/LOGGED/ADVICE），
 * **放行通知也落库（PASSED）**——供历史列表"静默"按钮反推规则（FilterBox 式"历史反推规则"交互）；
 * 隐私红线不变：内容仍仅存本地 filesDir、绝不上传/进日志；MAX 1000 条上限保护。
 */
class FoxNotificationListener : NotificationListenerService() {  // 通知监听服务类

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)  // 服务协程作用域（设置收集）
    private val engine = NotificationFilterEngine()  // 过滤引擎实例
    private val ruleStore = App.get().notificationRules  // 规则存储（App 单例，UI/服务共用同一 StateFlow）
    private val historyStore = App.get().notificationStore  // 通知历史存储（App 单例持有，避免重复实例）

    /**
     * 规则是否已就绪（审查 P0-#13）。
     *
     * rulesFlow 以 emptyList 为初始值，DataStore 首次发射前到达的通知会走"无规则放行"
     * 且不落库——开机瞬间的漏拦。改为：未就绪时把通知暂存，首次规则发射后按序回放。
     * 须声明在各 Flow 之前（2026-12-04）：收集运行在 Default 调度器，可能早于构造完成，后声明的初始值会覆盖收集结果。
     */
    @Volatile private var rulesReady = false  // 规则是否已完成首次加载
    /** 待回放通知（仅在 [rulesReady] 为 false 时写入）。 */
    private val pendingLock = Any()  // 保护 pending
    private val pendingNotifications = ArrayDeque<PendingNotification>()  // 暂存队列（有界）


    /**
     * 总开关最新值（审查 2026-12-04）：stateIn 初值为 false，DataStore 首次发射前补扫会被误判为"已关闭"而永不重试；
     * 在 onEach 内先更新此字段，开关首次为 true 时补扫一次。须声明在 enabledFlow 之前。
     */
    @Volatile private var latestEnabled = false

    /** 通知管理总开关内存快照：回调线程读内存零 I/O（§5.38）。 */
    private val enabledFlow: StateFlow<Boolean> = App.get().settings.notificationEnabled  // 总开关 Flow
        .onEach { enabled ->
            val becameOn = enabled && !latestEnabled
            latestEnabled = enabled
            if (becameOn && rulesReady && instance === this) sweepActive()  // 开关晚于规则就绪：补扫一次
        }
        .stateIn(scope, SharingStarted.Eagerly, false)  // 常驻收集为 StateFlow，默认 false

    /**
     * 最新组装规则（2026-12-04）：onEach 内 [rulesFlow].value 尚未更新（真机补扫读到 0 条），
     * 回放/补扫/判定统一读此字段。须声明在 rulesFlow 之前，避免收集先于字段初始化执行。
     */
    @Volatile private var latestRules: List<NotificationRule> = emptyList()

    /**
     * 生效规则内存快照（§10.5 N2-a 任务④）：**模式组装流**——
     * 当前拦截模式（DataStore）与用户自定义规则（DataStore）任一变化时，
     * 经 NotificationModeStore.assemble 组合出"预置模式规则（动作已覆盖）⊕ 用户规则（优先级提升）"，
     * 常驻收集为 StateFlow，回调线程读内存零 I/O；模式切换经此链路即时生效（零新代码，复用 §5.38 机制）。
     */
    private val rulesFlow: StateFlow<List<NotificationRule>> = combine(  // 组合流：模式 ⊕ 用户规则
        App.get().settings.notificationMode,  // 当前模式 ID Flow
        ruleStore.rules  // 用户自定义规则 Flow
    ) { modeId, userRules ->  // 任一上游变化即重组
        App.get().notificationModes.assemble(modeId, userRules)  // 组装（动作覆盖 + 优先级提升在此完成）
    }.onEach { rules ->  // 组装结果观测（§5.44）：消除"规则 0 条就绪"冷启动竞态盲区
        latestRules = rules  // 先于回放/补扫更新
        Logger.i("通知规则组装完成：生效 ${rules.size} 条")  // 记录生效规则数（仅数量，不含内容）
        if (!rulesReady) {  // 首次真实发射（不是 stateIn 的初始 emptyList）
            rulesReady = true  // 标记就绪
            val drained = synchronized(pendingLock) {  // 取走暂存并清空
                if (pendingNotifications.isEmpty()) emptyList()
                else pendingNotifications.toList().also { pendingNotifications.clear() }
            }
            if (drained.isNotEmpty()) {  // 冷启动窗口内到达的通知
                Logger.i("event=listener_replay count=${drained.size}")  // 观测回放规模
                drained.forEach { p ->  // 按到达顺序回放
                    runCatching { processNotification(p.incoming, p.key) }
                        .onFailure { Logger.w("暂存通知回放异常", it) }  // 单条失败不影响后续
                }
            }
            if (instance === this) sweepActive()  // 已连接：补扫通知栏现存通知
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())  // 常驻收集为 StateFlow，默认空列表

    /** 应用名缓存：包名 → 显示名（PackageManager 查询昂贵，命中通知才查，WindowEventProcessor 同款策略）。 */
    private val appLabelCache = ConcurrentHashMap<String, String>()  // 应用名缓存表
    /** 渠道名缓存："包名|渠道ID" → 渠道显示名（getNotificationChannel 是 binder 调用，须缓存）。 */
    private val channelNameCache = ConcurrentHashMap<String, String>()  // 渠道名缓存表

    /** 未命中采样日志时间表（§5.44）："包名" → 上次采样毫秒，30s 按包名采样对齐 §5.40 C2。 */
    private val lastUnmatchedLogAt = ConcurrentHashMap<String, Long>()  // 未命中采样时间表

    /** 暂存通知：只保留执行动作所需的最小字段（StatusBarNotification 不宜长期持有）。 */
    private data class PendingNotification(val incoming: IncomingNotification, val key: String)

    override fun onCreate() {  // 服务创建回调
        super.onCreate()  // 调用父类
        instance = this  // 暴露运行实例（看门狗/UI 状态检测用，对齐无障碍服务模式）
        Logger.i("通知监听服务已创建")  // 记录创建
    }

    override fun onDestroy() {  // 服务销毁回调
        // 审查 P0-#9：只清"自己"的引用。系统重建监听时可能先连上新实例、再回调旧实例的
        // onDestroy/onListenerDisconnected，无条件置空会抹掉新实例——看门狗长期误判掉绑。
        if (instance === this) instance = null  // 只清自己的引用
        scope.cancel()  // 取消协程作用域（常驻收集随之停止）
        Logger.i("通知监听服务已销毁")  // 记录销毁
        super.onDestroy()  // 调用父类
    }

    override fun onListenerConnected() {  // 监听连接成功回调（用户授权/系统绑定）
        super.onListenerConnected()  // 调用父类
        instance = this  // 系统重新绑定后实例必须恢复（断连时已清空）
        ListenerHealthCoordinator.onConnected(this)  // 心跳落盘 + 清退避 + 撤销告警
        Logger.i("event=listener_connected rules=${latestRules.size}")  // 结构化事件：连接与规则数
        if (rulesReady) sweepActive()  // 规则未就绪时由首次规则发射处补扫
    }

    override fun onListenerDisconnected() {  // 监听断开回调（用户撤销/系统解绑）
        super.onListenerDisconnected()  // 调用父类
        val reason = ListenerHealthCoordinator.classifyDisconnect(this)  // 断连原因码
        // 审查 P0-#9：对齐无障碍侧 `if (instance === this)` 修法。新实例先连、旧实例后断时，
        // 无条件置空会把新实例抹掉，看门狗随即误判"掉绑"并触发多余重绑。
        if (instance === this) instance = null  // 只清自己的引用
        ListenerHealthCoordinator.onDisconnected(this, reason)  // 落盘断连 + 按退避调度重绑
        // 结构化事件补 enabled 字段：vivo FORCE STOP 与"用户撤销授权"在回调上无法区分，
        // 只有 enabled=true 且实例消失才说明是系统侧冻结（可据此判 FORCE_STOPPED_SUSPECT）
        val stillEnabled = NotificationManagerCompat.getEnabledListenerPackages(this)
            .contains(packageName)  // 系统授权列表是否仍含本包
        Logger.event(
            Logger.Level.W,
            "listener_disconnected",
            "reason" to reason.code,
            "enabled" to stillEnabled
        )  // 结构化断连事件（与协调器日志合并为一条，避免重复计数）
        // requestRebind 由协调器按退避执行：立即狂刷在 ColorOS 上被证伪（10-23/24 成功 0 次）
        ServiceWatchdog.scheduleQuickCheck(this)  // WorkManager 兜底复核（Alarm 之外的二级保障）
    }

    // 注意：NotificationListenerService 没有 onListenerRemoved 回调；用户撤销授权走
    // onListenerDisconnected，清理逻辑已在那里统一处理（避免实现不存在的回调）。

    /**
     * 通知到达回调：完整处理链路。
     *
     * 全程 runCatching 兜底（对齐无障碍服务 per-event 护栏）：单条通知异常
     * 不拖垮服务，失败仅记日志。
     */
    override fun onNotificationPosted(sbn: StatusBarNotification?) {  // 通知到达回调
        runCatching {  // 单事件兜底护栏
            if (sbn == null) return  // 空通知直接返回
            if (sbn.packageName == packageName) return  // 自我短路：小狐自身通知（跳过提示/看门狗引导）不处理，防自我干扰
            ListenerHealthCoordinator.recordDelivery(this)  // 心跳：最近送达时间（60s 节流落盘）
            if (!latestEnabled) return  // 总开关关闭，不处理（也不落库）
            val incoming = toIncoming(sbn)  // 解析为引擎快照（解耦 StatusBarNotification）
            if (!rulesReady) {  // 审查 P0-#13：规则尚未完成首次加载
                val added = synchronized(pendingLock) {  // 有界暂存
                    if (pendingNotifications.size < MAX_PENDING) {
                        pendingNotifications.addLast(PendingNotification(incoming, sbn.key))
                        true
                    } else false
                }
                logUnmatchedSampled(
                    incoming.packageName,
                    incoming.channelId,
                    if (added) "规则未就绪，暂存待回放" else "规则未就绪且暂存已满，放行"
                )
                return  // 等首次规则发射后统一处理
            }
            processNotification(incoming, sbn.key)  // 正常处理
        }.onFailure { Logger.w("处理通知异常", it) }  // 异常仅记日志，不崩服务
    }

    private fun toIncoming(sbn: StatusBarNotification) = IncomingNotification(
        packageName = sbn.packageName ?: "",  // 来源包名
        channelId = sbn.notification?.channelId ?: "",  // 渠道 ID（API 26+ 必有；极旧风格可能 null）
        title = sbn.notification?.extras  // 取通知 extras
            ?.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() ?: "",  // 标题（可能空）
        text = sbn.notification?.extras  // 取通知 extras
            ?.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString() ?: "",  // 正文（可能空）
        channelName = resolveChannelName(sbn.packageName ?: "", sbn.notification?.channelId ?: "", sbn.key),  // 渠道显示名
        category = sbn.notification?.category ?: ""  // 标准通知分类
    )

    @Volatile private var lastSweepAt = -SWEEP_MIN_GAP_MS  // 上次补扫（elapsedRealtime）

    /**
     * 通知栏补扫（2026-12-04）：监听断开/进程被冻结期间到达的通知收不到 onNotificationPosted，
     * 重连（且规则就绪）后对现存通知补做一次判定，只取消命中静默/清除的，放行的不落库避免重复。
     */
    private fun sweepActive() {
        if (!latestEnabled) return  // 总开关关闭（读 onEach 先更新的字段，不读可能滞后的 enabledFlow.value）
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastSweepAt < SWEEP_MIN_GAP_MS) return  // 真机：连接回调与规则就绪同时触发，同一毫秒补扫两次
        lastSweepAt = now
        runCatching {
            val active = activeNotifications.orEmpty()
                .filter { it.packageName != packageName }  // 跳过小狐自身通知
                .map { it.key to toIncoming(it) }
            val targets = engine.sweep(latestRules, active)
            val byKey = active.toMap()
            targets.forEach { (key, rule) -> executeAction(key, byKey.getValue(key), rule) }
            Logger.i("event=listener_sweep active=${active.size} cancelled=${targets.size}")
        }.onFailure { Logger.w("通知栏补扫失败", it) }
    }

    /**
     * 单条通知的匹配与动作执行（冷启动回放也走这里）。
     *
     * @param incoming 通知快照
     * @param key 系统通知 key（取消时使用）
     */
    private fun processNotification(incoming: IncomingNotification, key: String) {  // 匹配并执行
        val rules = latestRules  // 读规则内存快照
        if (rules.isEmpty()) {  // 无规则不处理（省电；放行通知一律不落库，见类注释）
            logUnmatchedSampled(incoming.packageName, incoming.channelId, "无规则放行")  // §5.44 采样：规则未就绪
            return
        }
        val hit = engine.evaluate(rules, incoming)  // 引擎匹配（护栏先于一切规则）
        if (hit == null) {  // 未命中任何规则
            logUnmatchedSampled(incoming.packageName, incoming.channelId, "未命中放行")  // §5.44 采样：来了但没命中
            recordPassed(incoming)  // §5.45 放行通知落库（PASSED），供历史列表"静默"按钮反推规则
            return
        }
        executeAction(key, incoming, hit)  // 执行命中动作
    }

    /**
     * 执行命中规则的动作（SILENCE/DISMISS/LOG_ONLY/CHANNEL_ADVICE）并落库。
     *
     * SILENCE 与 DISMISS 都调用 cancelNotification（毫秒级静默），
     * 区别仅在落库的动作标注（N2 细化语义：DISMISS 或将改为"记录后从通知栏清除并归档"）。
     */
    private fun executeAction(key: String, incoming: IncomingNotification, rule: NotificationRule) {  // 执行动作方法
        val actionStr = when (rule.action) {  // 按动作类型分支
            NotificationActionType.SILENCE -> {  // 静默取消
                cancelNotification(key)  // 毫秒级取消（NotificationListenerService API，无返回值；成功与否由通知是否仍在栏验证）
                NotificationStore.ACTION_SILENCED  // 落库动作
            }
            NotificationActionType.DISMISS -> {  // 记录并清除
                cancelNotification(key)  // 同样取消（语义差异见方法注释）
                NotificationStore.ACTION_DISMISSED  // 落库动作
            }
            NotificationActionType.LOG_ONLY -> NotificationStore.ACTION_LOGGED  // 仅记录不动通知
            NotificationActionType.CHANNEL_ADVICE -> NotificationStore.ACTION_ADVICE  // 渠道建议（N1 雏形：仅落库标记，N2 加引导 UI）
        }
        // 隐私红线：日志只记包名+渠道+动作+规则 ID，绝不输出标题/正文
        Logger.i("通知命中 ${rule.id}(${rule.action})：${incoming.packageName}/${incoming.channelId}")  // 记录命中
        historyStore.record(  // 历史落库（内容仅存本地，见 NotificationRecord 隐私注释）
            NotificationRecord(
                appName = resolveAppName(incoming.packageName),  // 应用显示名（缓存优先）
                packageName = incoming.packageName,  // 包名
                channelId = incoming.channelId,  // 渠道 ID
                channelName = incoming.channelName,  // 渠道显示名（解析时已取）
                title = incoming.title.take(200),  // 标题（本地保存，截断 200 防异常超长）
                text = incoming.text.take(500),  // 正文（本地保存，截断 500 防异常超长）
                action = actionStr,  // 处理结果动作
                ruleId = rule.id,  // 命中规则 ID
                timestamp = System.currentTimeMillis()  // 到达时间戳
            )
        )
    }

    /**
     * 未命中通知采样日志（§5.44）：消除"零拦截"观测盲区。
     *
     * 放行/无规则两个静默出口既不落库也不打日志，日常观察时无法区分
     * "根本没通知来"与"来了但没命中词库"——按包名 30s 采样输出一条 debug 日志
     * （对齐 §5.40 C2 静默路径采样精神）。
     * 隐私红线：只记包名 + 渠道 ID，绝不输出标题/正文。
     *
     * @param pkg 来源包名
     * @param channelId 渠道 ID
     * @param reason 静默原因（无规则放行 / 未命中放行）
     */
    private fun logUnmatchedSampled(pkg: String, channelId: String, reason: String) {  // 未命中采样日志方法
        val now = System.currentTimeMillis()  // 当前毫秒
        val last = lastUnmatchedLogAt[pkg] ?: 0L  // 上次采样时间（缺省 0 视为可采样）
        if (now - last < 30000L) return  // 30s 内已采样过该包名，跳过
        lastUnmatchedLogAt[pkg] = now  // 更新时间表
        Logger.d("通知$reason($pkg/$channelId)")  // 采样输出（只记包名+渠道，隐私红线）
    }

    /**
     * 放行通知落库（§5.45）：未命中任何规则的通知以 [NotificationStore.ACTION_PASSED] 落库，
     * 供历史列表"静默"按钮反推规则——用户从"最近通知"里挑烦人的来源一键生成规则。
     * 隐私红线：title/text 仅存本地 filesDir，本方法不输出任何日志。
     *
     * @param incoming 到达通知快照
     */
    private fun recordPassed(incoming: IncomingNotification) {  // 放行通知落库方法
        historyStore.record(  // 落库（内容仅存本地）
            NotificationRecord(  // 构造记录
                appName = resolveAppName(incoming.packageName),  // 应用显示名
                packageName = incoming.packageName,  // 包名
                channelId = incoming.channelId,  // 渠道 ID
                channelName = incoming.channelName,  // 渠道显示名（解析时已取）
                title = incoming.title.take(200),  // 标题截断
                text = incoming.text.take(500),  // 正文截断
                action = NotificationStore.ACTION_PASSED,  // 动作 = 放行
                ruleId = "",  // 未命中规则，无规则 ID
                timestamp = System.currentTimeMillis()  // 时间戳
            )
        )
    }

    /** 解析应用显示名（缓存优先；未命中查 PackageManager，失败回退包名）。 */
    private fun resolveAppName(pkg: String): String = AppLabelResolver.resolve(packageManager, pkg, appLabelCache)  // 复用公共应用名解析器（§5.51）

    /** 解析渠道显示名（缓存优先；无渠道或查询失败返回空串）。 */
    /**
     * 渠道显示名。
     *
     * 2026-12-04 修正：原实现调用 NotificationManager.getNotificationChannel(pkg, channelId)，
     * 该重载的参数实为"本应用的渠道 ID + 会话 ID"，查不到他应用渠道，恒返回空串。
     * 监听服务取他应用渠道的正规途径是 Ranking.getChannel()（API 26+），按通知 key 查询。
     * 取不到时不缓存空串，下一条同渠道通知再试。
     */
    private fun resolveChannelName(pkg: String, channelId: String, sbnKey: String?): String {  // 解析渠道名方法
        if (channelId.isEmpty()) return ""  // 无渠道直接空串
        val cacheKey = "$pkg|$channelId"  // 缓存键：包名+渠道 ID
        channelNameCache[cacheKey]?.let { return it }  // 缓存优先
        if (sbnKey == null) return ""
        val name = runCatching {  // 查询兜底
            val ranking = NotificationListenerService.Ranking()
            if (currentRanking?.getRanking(sbnKey, ranking) == true) ranking.channel?.name?.toString().orEmpty() else ""
        }.getOrDefault("")  // 查询异常回退空串
        if (name.isNotEmpty()) channelNameCache[cacheKey] = name
        return name
    }

    companion object {  // 静态成员：运行实例与权限状态检测（UI/看门狗共用）
        /** 暂存上限：冷启动窗口只有几十毫秒，20 条足够覆盖且不会造成明显内存占用。 */
        private const val MAX_PENDING = 20

        /** 补扫最小间隔：同一次重连只补扫一次。 */
        private const val SWEEP_MIN_GAP_MS = 2_000L

        /** 当前运行的服务实例（@Volatile 保证跨线程可见，对齐 SkipAccessibilityService.instance 模式）。 */
        @Volatile var instance: FoxNotificationListener? = null  // 运行实例，null = 未连接

        /**
         * 通知访问权限是否已授权（两层检测，对齐无障碍服务检测模式 §3.1）：
         * 1. 服务实例存在 = 系统已绑定（最可靠）；
         * 2. 回退 androidx 包级检测：NotificationManagerCompat.getEnabledListenerPackages 含本应用包名
         *    （Settings.Secure.ENABLED_NOTIFICATION_LISTENERS 为 @hide 常量不可直接引用，androidx 封装是官方推荐替代）。
         */
        fun isPermissionGranted(context: Context): Boolean {  // 权限状态检测方法
            if (instance != null) return true  // 实例在连，直接视为已授权
            return NotificationManagerCompat.getEnabledListenerPackages(context)  // 读系统授权的监听器包名列表
                .contains(context.packageName)  // 包名在列表内即已授权
        }
    }
}
