@file:OptIn(kotlin.ExperimentalStdlibApi::class)  // 文件级 OptIn：允许使用实验性标准库 API

package com.ltt.gkd.data.rule

import android.content.Context
import com.ltt.gkd.util.Logger
import com.ltt.gkd.util.PatternUtils
import com.ltt.gkd.util.globalMoshi
import com.squareup.moshi.JsonReader
import com.squareup.moshi.adapter
import okio.Buffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLong

/**
 * 规则仓库的一次完整快照（R-M2）。
 *
 * 旧实现用 6 个独立 StateFlow 分别更新，UI 可能读到"规则已更新、合集还是旧值"的中间态。
 * 改为一次 `_snapshot.value = ...` 原子替换，所有派生 Flow 都从同一快照取值。
 *
 * @property rules 合并后规则（按 priority 降序）
 * @property localRules 本地规则
 * @property subscribedRules 已安装应用 + 通用兜底的订阅规则
 * @property subscribedInactive 未安装应用的订阅规则（仅展示）
 * @property builtInRules 内置规则
 * @property builtInGroups 内置合集分组
 * @property overrides 被更高优先级来源覆盖的规则 ID → 来源
 * @property installedPackagesVersion 已安装应用集合缓存的时间戳（0=尚未查询）
 */
data class RuleSnapshot(
    val rules: List<Rule> = emptyList(),
    val localRules: List<Rule> = emptyList(),
    val subscribedRules: List<Rule> = emptyList(),
    val subscribedInactive: List<Rule> = emptyList(),
    val builtInRules: List<Rule> = emptyList(),
    val builtInGroups: List<RuleGroup> = emptyList(),
    val overrides: Map<String, RuleSource> = emptyMap(),
    val installedPackagesVersion: Long = 0L
)

/**
 * 由单一 [StateFlow] 派生的只读 StateFlow。
 *
 * 不创建额外协程、不需要 CoroutineScope：`value` 直接按当前快照计算，
 * `collect` 转发源 Flow 并按派生值去重，满足 StateFlow 的"始终有值 + 不重复发射"契约。
 */
private class SnapshotDerivedFlow<T>(
    private val source: StateFlow<RuleSnapshot>,
    private val selector: (RuleSnapshot) -> T
) : StateFlow<T> {

    override val value: T get() = selector(source.value)

    override val replayCache: List<T> get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        var last: Any? = UNSET
        source.collect { snapshot ->
            val next = selector(snapshot)
            if (last === UNSET || last != next) {
                last = next
                collector.emit(next)
            }
        }
        error("StateFlow 不会正常结束")
    }

    private companion object {
        private val UNSET = Any()
    }
}

/**
 * 规则仓库：管理三类规则来源。
 *
 * 规则源：
 * 1. BUILT_IN  → assets/rules/ 下的 .json（内置，只读，随 APK 发布）
 * 2. LOCAL     → filesDir/rules/local/ 下的 .json（本地，私人，按 createdAt 倒序）
 * 3. SUBSCRIBED → filesDir/rules/subscribed/ 下的 .json（订阅，共享，按 subscribers 倒序）
 *
 * 合并顺序（后者覆盖前者）：BUILT_IN → LOCAL → SUBSCRIBED
 * 同 ID 规则：订阅优先于本地，本地优先于内置（让用户能用更新版本覆盖内置默认值）
 */
open class RuleRepository(private val context: Context) {  // 规则仓库类，可被继承便于扩展

    companion object {  // 静态常量与工厂方法
        /** 本地规则子目录（相对于 filesDir）。 */
        const val LOCAL_DIR_PATH = "rules/local"  // 本地规则子目录路径常量
        /** 订阅规则子目录（相对于 filesDir）。 */
        const val SUBSCRIBED_DIR_PATH = "rules/subscribed"  // 订阅规则子目录路径常量
        /** 本地规则文件名前缀。 */
        const val LOCAL_FILE_PREFIX = "manual_"  // 本地规则文件名前缀常量

        /** 已安装应用缓存的有效期（毫秒）。 */
        private const val INSTALLED_CACHE_TTL_MS = 10 * 60 * 1000L

        /** 内置规则在 assets 下的目录名。 */
        private const val ASSETS_RULES_DIR = "rules"

        /** 当前支持的最高规则集格式版本（n2：未知版本拒绝加载，避免按错误语义解析）。 */
        const val MAX_RULE_SET_VERSION = 1
    }

    private val ruleSetAdapter = globalMoshi.adapter<RuleSet>()  // 从全局 Moshi 获取 RuleSet 的 JSON 适配器（已注册所有 KSP adapter）
    private val ruleAdapter = globalMoshi.adapter<Rule>()  // 单条规则适配器：容错解析时逐条使用

    private val localDir = File(context.filesDir, LOCAL_DIR_PATH).apply { // 本地规则目录，不存在则创建
        context.filesDir.mkdirs() // 确保根 filesDir 存在（Robolectric 等测试环境可能未预创建）
        mkdirs() // 创建子目录
    }
    private val subscribedDir = File(context.filesDir, SUBSCRIBED_DIR_PATH).apply { // 订阅规则目录，不存在则创建
        context.filesDir.mkdirs() // 确保根 filesDir 存在（Robolectric 等测试环境可能未预创建）
        mkdirs() // 创建子目录
    }

    /** 订阅目录（用于 RuleListActivity、RuleSubscriptionService 等外部写文件）。 */
    val subscribedDirFile: File get() = subscribedDir  // 暴露订阅目录的只读属性

    /** 唯一事实源：整仓快照，一次原子替换（R-M2）。 */
    private val _snapshot = MutableStateFlow(RuleSnapshot())  // 单一快照源
    /** 当前完整快照（诊断/测试用）。 */
    val snapshot: StateFlow<RuleSnapshot> = _snapshot.asStateFlow()  // 对外暴露完整快照

    /** 合并后规则（派生自 [snapshot]，兼容原调用点）。 */
    val rules: StateFlow<List<Rule>> = SnapshotDerivedFlow(_snapshot) { it.rules }  // 派生：合并规则
    /** 本地规则。 */
    val localRules: StateFlow<List<Rule>> = SnapshotDerivedFlow(_snapshot) { it.localRules }  // 派生：本地规则
    /** 订阅规则（已安装应用 + 通用兜底）。 */
    val subscribedRules: StateFlow<List<Rule>> = SnapshotDerivedFlow(_snapshot) { it.subscribedRules }  // 派生：生效订阅
    /** 未安装应用订阅规则（仅展示，不参与匹配）。 */
    val subscribedInactive: StateFlow<List<Rule>> = SnapshotDerivedFlow(_snapshot) { it.subscribedInactive }  // 派生：未激活订阅
    /** 内置规则。 */
    val builtInRules: StateFlow<List<Rule>> = SnapshotDerivedFlow(_snapshot) { it.builtInRules }  // 派生：内置规则
    /** 规则 ID → 覆盖它的来源。 */
    val overrides: StateFlow<Map<String, RuleSource>> = SnapshotDerivedFlow(_snapshot) { it.overrides }  // 派生：覆盖关系
    /** 内置合集分组。 */
    val builtInGroups: StateFlow<List<RuleGroup>> = SnapshotDerivedFlow(_snapshot) { it.builtInGroups }  // 派生：合集分组

    /** 串行化 reload：避免订阅写入与导入同时触发两次合并，读到半写入的 JSON。 */
    private val reloadLock = Mutex()

    /** 请求代数：每次 [reload] 进入即 +1，用于合并并发刷新请求（R-M2 单飞）。 */
    private val requestedReloads = AtomicLong(0)
    /** 已服务代数：一次 reload 完成时把当时所有已排队请求一并标记为已服务。 */
    private val servedReloads = AtomicLong(0)
    /** 实际执行合并的次数（测试观测并发是否被合并）。 */
    internal var reloadExecutionCount = 0
        private set

    /** 已安装应用集合缓存；TTL 10 分钟，避免每条通知/每次导入都全量查询 PackageManager。 */
    @Volatile
    private var installedPackagesCache: Set<String>? = null

    @Volatile
    private var installedPackagesAt: Long = 0L

    /**
     * 上次成功加载时的规则数据版本指纹（§5.63）。
     *
     * 无障碍重连会触发 reload（5 天 415 次），但规则文件通常根本没变——
     * 把"文件名+大小+修改时间+内置清单+失效计数"拼成指纹，未变化时直接跳过全量解析。
     */
    @Volatile
    private var lastDataVersion: String? = null

    /** 数据版本失效计数：包变更/本地规则写入等无法从文件元数据可靠体现的变化用它强制换版本。 */
    @Volatile
    private var versionNonce: Long = 0L

    /**
     * 失效已安装应用缓存。
     *
     * 调用时机：安装/卸载应用后（B5 的包变更广播），以及用户手动刷新规则时。
     * 未调用时最多滞后 [INSTALLED_CACHE_TTL_MS]，不会永久错误。
     */
    fun invalidateInstalledPackages() {
        installedPackagesCache = null
        installedPackagesAt = 0L
        versionNonce++ // 已安装集合变化必须重新过滤，禁止被数据版本短路
    }

    private fun installedPackages(): Set<String> {
        val now = System.currentTimeMillis()
        installedPackagesCache?.let { if (now - installedPackagesAt < INSTALLED_CACHE_TTL_MS) return it }
        val pkgs = runCatching {
            context.packageManager.getInstalledPackages(0).map { it.packageName }.toSet()
        }.getOrDefault(emptySet())
        installedPackagesCache = pkgs
        installedPackagesAt = now
        return pkgs
    }

    /**
     * 重新加载所有来源的规则并合并。
     *
     * 调用时机：应用启动、本地/订阅规则变更后、规则刷新按钮。
     * 执行流程：
     * 1. 读取 assets/rules/ 下内置规则
     * 2. 读取本地目录（按 createdAt 倒序）
     * 3. 读取订阅目录（按 subscribers 倒序）
     * 4. 同 ID 规则按 BUILT_IN → LOCAL → SUBSCRIBED 顺序覆盖
     * 5. 合并后按 priority 倒序输出到 [rules]
     */
    suspend fun reload() = withContext(Dispatchers.IO) {  // 重新加载并合并规则，运行在 IO 线程
        val myRequest = requestedReloads.incrementAndGet()  // 登记本次刷新请求
        reloadLock.withLock {  // 串行化，避免并发合并
            // 单飞：等待锁期间若已有一次合并覆盖了本次请求，直接复用结果，避免重复全量 IO。
            if (servedReloads.get() >= myRequest) return@withLock
            runCatching { reloadInternal() }  // 失败保留上一份快照，不把 UI 置空
                .onFailure { Logger.w("规则加载失败，保留上一份快照", it) }  // 记录异常
            servedReloads.set(requestedReloads.get())  // 本次快照已覆盖所有排队请求
        }
    }

    /** 真正的加载逻辑；调用方必须已持有 [reloadLock]。 */
    private suspend fun reloadInternal() {
        val dataVersion = computeDataVersion() // 规则数据版本指纹
        if (dataVersion == lastDataVersion) { // 数据未变化：跳过全量解析（重连触发的高频 reload 直接零成本）
            Logger.d("规则数据版本未变化，跳过全量解析") // 记录短路
            return // 直接复用上一份快照
        }
        // 1. 内置（仅保留已安装应用的规则 + 通用兜底规则）
        val installedPkgs = installedPackages()  // 带 TTL 缓存的已安装包名集合
        val builtInRs = readBuiltInRules()  // 读取所有内置规则集（文件名 → RuleSet）
        // 按合集（RuleSet）分组：每组仅保留通用兜底或已安装应用的规则，并标记为内置来源
        val builtInGroups = builtInRs.map { (fileName, rs) ->  // 遍历每个内置规则集
            RuleGroup(  // 构造合集分组
                name = rs.name,  // 合集名取自规则集名
                fileName = fileName,  // 来源文件名（预览用）
                rules = rs.rules  // 该合集的规则
                    .filter { it.packageName.isEmpty() || it.packageName in installedPkgs }  // 仅保留通用兜底或已安装应用
                    .map { it.copy(source = RuleSource.BUILT_IN) }  // 标记为内置来源
            )
        }.filter { it.rules.isNotEmpty() }  // 过滤掉没有可见规则的合集
        val builtInRules = builtInGroups.flatMap { it.rules }  // 展平各合集规则，得到内置规则总表
        Logger.d("加载内置规则 ${builtInRules.size} 条 / ${builtInGroups.size} 个合集（过滤未安装应用后）")  // 输出调试日志

        // 2. 本地（按 createdAt 倒序）
        val localRs = readRulesFromDir(localDir)  // 读取本地目录下所有规则集
        val localRules = localRs.flatMap { it.rules }.map { it.copy(source = RuleSource.LOCAL) }  // 展平并标记为本地来源
            .sortedByDescending { it.createdAt }  // 按创建时间倒序
        Logger.d("加载本地规则 ${localRules.size} 条")  // 输出调试日志

        // 3. 订阅（按 subscribers 倒序）
        val subscribedRs = readRulesFromDir(subscribedDir)  // 读取订阅目录下所有规则集
        val allSubscribed = subscribedRs.flatMap { it.rules }.map { it.copy(source = RuleSource.SUBSCRIBED) }  // 展平并标记为订阅来源
            .sortedByDescending { it.subscribers }  // 按订阅数倒序
        // 按已安装应用过滤：已安装 + 通用兜底进入生效列表，未安装的归入待激活列表（新装应用后下次 reload 自动激活）
        val subscribedRules = allSubscribed.filter { it.packageName.isEmpty() || it.packageName in installedPkgs }  // 已安装应用或通用兜底
        val subscribedInactive = allSubscribed.filter { it.packageName.isNotEmpty() && it.packageName !in installedPkgs }  // 未安装应用
        Logger.d("加载订阅规则 ${subscribedRules.size} 条 / 未安装 ${subscribedInactive.size} 条")  // 输出调试日志

        // 合并（后者覆盖前者）：BUILT_IN → LOCAL → SUBSCRIBED
        val merged = LinkedHashMap<String, Rule>()  // 合并用的有序 Map，按 ID 去重
        val overrides = LinkedHashMap<String, RuleSource>()  // 记录每条被覆盖规则最终由哪个来源接管
        builtInRules.forEach { merged[it.id] = it }  // 先放入内置规则
        localRules.forEach { rule ->  // 本地规则覆盖同 ID 内置规则
            if (merged[rule.id]?.source == RuleSource.BUILT_IN) overrides[rule.id] = RuleSource.LOCAL  // 记录内置被本地覆盖
            merged[rule.id] = rule  // 本地规则生效
        }
        subscribedRules.forEach { rule ->  // 订阅规则覆盖同 ID 本地/内置规则
            if (merged.containsKey(rule.id)) overrides[rule.id] = RuleSource.SUBSCRIBED  // 记录被订阅覆盖
            merged[rule.id] = rule  // 订阅规则生效
        }
        // 按 priority 降序输出（让高优先级规则先匹配），并一次原子替换整仓快照（R-M2）。
        val mergedRules = merged.values.sortedByDescending { it.priority }  // 合并后按优先级降序
        _snapshot.value = RuleSnapshot(  // 单次原子替换：所有派生 Flow 同步看到一致数据
            rules = mergedRules,
            localRules = localRules,
            subscribedRules = subscribedRules,
            subscribedInactive = subscribedInactive,
            builtInRules = builtInRules,
            builtInGroups = builtInGroups,
            overrides = overrides,
            installedPackagesVersion = installedPackagesAt
        )
        lastDataVersion = dataVersion // 只有成功合并才记录版本，失败下次仍会重试
        reloadExecutionCount++  // 观测实际合并次数
        Logger.i("规则仓库就绪：合并后 ${merged.size} 条")  // 输出信息日志
    }

    /**
     * 计算规则数据版本指纹（§5.63）。
     *
     * 覆盖所有会影响合并结果的输入：内置清单（随 APK 变化）、本地/订阅目录下每个 .json
     * 的文件名+大小+修改时间、以及无法从文件元数据体现的失效计数（[versionNonce]）。
     */
    private fun computeDataVersion(): String {
        val sb = StringBuilder() // 指纹缓冲
        sb.append("nonce=").append(versionNonce).append('|') // 显式失效计数
        runCatching {
            context.assets.list(ASSETS_RULES_DIR)?.sorted()?.forEach { sb.append(it).append(';') } // 内置清单
        }
        listOf(localDir, subscribedDir).forEach { dir -> // 本地与订阅目录
            sb.append('|')
            dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } // 只统计规则文件
                ?.sortedBy { it.name } // 排序保证指纹稳定
                ?.forEach { f ->
                    sb.append(f.name).append(':').append(f.length()).append(':').append(f.lastModified()).append(';')
                }
        }
        return sb.toString() // 作为版本指纹
    }

    // ---------- 本地规则写入 ----------

    /**
     * 保存单条本地规则到 filesDir/rules/local/manual_<id>.json。
     *
     * @param rule 待保存的规则（[Rule.id] 用于生成文件名，非法字符会被替换为 `_`）
     * @return 是否保存成功；失败会记录到日志
     */
    suspend fun saveLocalRule(rule: Rule): Boolean =  // 保存单条本地规则
        saveLocalRules(listOf(rule)) == 1  // 复用批量实现：一次写入、一次合并

    /**
     * 批量保存本地规则并只重新加载一次。
     *
     * 修复导入 N+1：旧实现每条规则 `saveLocalRule` 都触发一次全量 reload，
     * 导入 100 条规则会进行 100 次磁盘扫描 + PackageManager 查询。
     *
     * @param rules 待保存规则
     * @return 成功写入的条数
     */
    suspend fun saveLocalRules(rules: List<Rule>): Int = withContext(Dispatchers.IO) {
        reloadLock.withLock {
            var saved = 0
            rules.forEach { rule -> if (writeLocalRuleFile(rule)) saved++ }
            if (saved > 0) {
                reloadInternal() // 只合并一次
                servedReloads.set(requestedReloads.get()) // 本次合并已覆盖排队中的 reload 请求
            }
            saved
        }
    }

    private fun writeLocalRuleFile(rule: Rule): Boolean = runCatching {
        val safeId = PatternUtils.sanitizeFileId(rule.id)
        val fileName = "${LOCAL_FILE_PREFIX}$safeId.json"
        val rs = RuleSet(
            name = "本地规则",
            version = 1,
            author = rule.author,
            rules = listOf(rule)
        )
        localDir.mkdirs() // 双保险：写入前确保目录存在（Robolectric 下构造函数时 mkdirs 可能未生效）
        // 审查 P0-#17：改 tmp + 同目录 rename。原实现原地 writeText 截断写，
        // 进程在写到一半被杀就留下半个 JSON，而容错解析会整份丢弃 → 规则静默丢失。
        // 这里与订阅链路（SubscriptionSyncer）保持同一套原子替换策略。
        val target = File(localDir, fileName) // 最终文件
        val tmp = File(localDir, "$fileName.tmp") // 临时文件
        tmp.writeText(ruleSetAdapter.toJson(rs)) // 先写临时文件
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            ) // 同目录 rename，原子替换旧文件
        } catch (e: IOException) {
            tmp.delete() // 失败清理临时文件
            throw e // 旧文件未被破坏，保留上一次可用版本
        }
        versionNonce++ // 文件内容可能同长度同秒写入，显式换版本保证 reload 不被短路
        Logger.i("本地规则已保存 -> $fileName")
        true
    }.getOrElse {
        Logger.w("保存本地规则失败", it)
        false
    }

    /**
     * 删除本地规则文件（按规则 ID）。
     *
     * @param ruleId 待删除规则的 ID
     * @return 文件存在且删除成功返回 true；否则 false
     */
    suspend fun deleteLocalRule(ruleId: String): Boolean = withContext(Dispatchers.IO) {  // 删除本地规则方法，运行在 IO 线程
        reloadLock.withLock { // 与 reload 串行，避免删除后并发合并读到旧快照
            val safeId = PatternUtils.sanitizeFileId(ruleId)  // 替换 ID 中非法字符
            val file = File(localDir, "${LOCAL_FILE_PREFIX}$safeId.json")  // 定位规则文件
            val ok = if (file.exists()) file.delete() else false  // 文件存在则删除，否则视为失败
            if (ok) {
                versionNonce++ // 删除属于输入变化，显式换版本防短路
                reloadInternal()  // 删除成功则重新合并（已持锁，不再嵌套获取）
                servedReloads.set(requestedReloads.get())  // 本次合并已覆盖排队中的 reload 请求
            }
            ok  // 返回是否删除成功
        }
    }

    /** 列出本地规则文件名。 */
    fun listLocalRuleFiles(): List<String> =  // 列出本地规则文件名方法
        localDir.listFiles { f -> f.name.endsWith(".json") }  // 列出本地目录下所有 .json 文件
            ?.map { it.name }?.sorted() ?: emptyList()  // 取文件名并按字母序排序，空目录返回空列表

    /** 列出订阅规则文件名。 */
    fun listSubscribedRuleFiles(): List<String> =  // 列出订阅规则文件名方法
        subscribedDir.listFiles { f -> f.name.endsWith(".json") }  // 列出订阅目录下所有 .json 文件
            ?.map { it.name }?.sorted() ?: emptyList()  // 取文件名并按字母序排序，空目录返回空列表

    /** 列出内置规则文件名。 */
    fun listBuiltInRuleFiles(): List<String> =  // 列出内置规则文件名方法
        runCatching {  // 捕获异常以兼容 assets 读取失败
            context.assets.list("rules")?.filter { it.endsWith(".json") }?.sorted() ?: emptyList()  // 列出 assets/rules 下 .json 文件并排序
        }.getOrDefault(emptyList())  // 异常时返回空列表

    /**
     * 读取内置规则原始 JSON（UI 预览用）。
     *
     * @param name assets/rules/ 下的文件名（含 .json 后缀）
     * @return 文件内容；文件不存在或读取失败返回 null
     */
    fun readBuiltInRaw(name: String): String? = runCatching {  // 读取内置规则原始 JSON 方法
        context.assets.open("rules/$name").bufferedReader().use { it.readText() }  // 打开 assets 文件并读取全文
    }.getOrNull()  // 失败返回 null

    /**
     * 按 ID 查找单条规则（异步，R-m6）。
     *
     * 优先读取本地规则文件，未命中再查当前合并快照；文件 IO 在 IO 调度器执行，
     * 避免主线程（规则编辑页首帧）读盘造成卡顿或 ANR。
     *
     * @param ruleId 规则 ID
     * @return 找到的规则；ID 为空/不存在时返回 null
     */
    suspend fun findRuleById(ruleId: String): Rule? = withContext(Dispatchers.IO) {  // 异步按 ID 查找规则
        if (ruleId.isEmpty()) return@withContext null  // ID 为空直接返回 null
        val safeId = PatternUtils.sanitizeFileId(ruleId)  // 替换 ID 非法字符
        // 优先本地
        val localFile = File(localDir, "${LOCAL_FILE_PREFIX}$safeId.json")  // 定位本地规则文件
        if (localFile.exists()) {  // 本地文件存在
            runCatching { ruleSetAdapter.fromJson(localFile.readText()) }  // 解析 JSON
                .getOrNull()?.rules?.firstOrNull { it.id == ruleId }?.let { return@withContext it }  // 找到匹配 ID 则返回
        }
        // 退回到已加载快照
        rules.value.firstOrNull { it.id == ruleId }  // 从合并后的快照中查找
    }

    // ---------- 文件读取 ----------

    // 容错解析：从 Moshi 异常消息中提取字段名，日志只记字段不记整段 JSON
    private val requiredFieldRegex = Regex("Required value '([^']+)'")
    private val unknownFieldRegex = Regex("Cannot skip unknown field '([^']+)'")
    private val pathFieldRegex = Regex("at path \\$\\.rules\\[\\d+\\]\\.([\\w.]+)")
    private val allowedRuleFields = setOf(
        "id", "name", "packageName", "activity", "enabled", "priority", "throttleMs",
        "author", "createdAt", "subscribers", "source", "uploaded", "match", "action"
    )

    private fun JsonReader.nextStringOrNull(): String? = when (peek()) {
        JsonReader.Token.STRING -> nextString()
        JsonReader.Token.NULL -> { nextNull<Any?>(); null }
        else -> { skipValue(); null }
    }

    private fun JsonReader.nextIntOrNull(): Int? = when (peek()) {
        JsonReader.Token.NUMBER -> nextInt()
        JsonReader.Token.NULL -> { nextNull<Any?>(); null }
        else -> { skipValue(); null }
    }

    private fun readRuleId(reader: JsonReader): String? = runCatching {
        var id: String? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "id" -> id = reader.nextStringOrNull()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        id
    }.getOrNull()

    private fun fieldNameOf(t: Throwable): String? {
        val msg = t.message ?: return null
        requiredFieldRegex.find(msg)?.let { return it.groupValues[1] }
        unknownFieldRegex.find(msg)?.let { return it.groupValues[1] }
        pathFieldRegex.find(msg)?.let { return it.groupValues[1].substringAfterLast('.') }
        return null
    }

    /** 返回首个未知字段名；用于"多字段"规则整条跳过（Moshi 默认会静默忽略）。 */
    private fun firstUnknownField(reader: JsonReader): String? = runCatching {
        var unknown: String? = null
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            if (unknown == null && field !in allowedRuleFields) unknown = field
            reader.skipValue()
        }
        reader.endObject()
        unknown
    }.getOrNull()

    /**
     * 容错解析规则集：单条规则坏掉只跳过该条，不拖垮整个文件/启动。
     *
     * 内置资源解析失败记 E（显著），用户/订阅文件记 W；日志只带来源、规则 id 与字段名，
     * 不输出整段 JSON（避免订阅内容与规则正文进入日志）。
     */
    private fun parseRuleSetTolerant(raw: String, origin: String, builtIn: Boolean): RuleSet? {
        return runCatching {
            val reader = JsonReader.of(Buffer().writeUtf8(raw))
            var name = ""
            var version = -1
            var author = ""
            val rules = mutableListOf<Rule>()
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "name" -> name = reader.nextStringOrNull() ?: ""
                    "version" -> version = reader.nextIntOrNull() ?: -1
                    "author" -> author = reader.nextStringOrNull() ?: ""
                    "rules" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            val id = readRuleId(reader.peekJson())
                            val unknown = firstUnknownField(reader.peekJson())
                            if (unknown != null) {
                                val msg = "规则解析跳过 origin=$origin id=${id ?: "-"} field=$unknown"
                                if (builtIn) Logger.e(msg) else Logger.w(msg)
                                reader.skipValue()
                                continue
                            }
                            runCatching { ruleAdapter.fromJson(reader.peekJson()) }
                                .onSuccess { parsed -> if (parsed != null) rules += parsed }
                                .onFailure { t ->
                                    val msg = "规则解析跳过 origin=$origin id=${id ?: "-"} field=${fieldNameOf(t) ?: "unknown"}"
                                    if (builtIn) Logger.e(msg) else Logger.w(msg)
                                }
                            reader.skipValue()
                        }
                        reader.endArray()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            RuleSet(name, version, author, rules)
        }.getOrElse { t ->
            val msg = if (builtIn) "内置规则集解析失败 origin=$origin" else "规则集解析失败 origin=$origin"
            if (builtIn) Logger.e(msg, t) else Logger.w(msg, t)
            null
        }
    }

    /**
     * 读取 assets/rules/ 目录下的所有内置规则文件。
     *
     * 单个文件解析失败不影响其它文件，错误会被记录到日志并跳过。
     *
     * @return 解析成功的 (文件名 → RuleSet) 列表，按文件名排序（顺序稳定）
     */
    private fun readBuiltInRules(): List<Pair<String, RuleSet>> {  // 读取所有内置规则集方法（保留文件名）
        val names = runCatching { context.assets.list("rules") ?: emptyArray() }.getOrDefault(emptyArray())  // 列出 assets/rules 目录下所有文件名
        return names.filter { it.endsWith(".json") }.sorted().mapNotNull { name ->  // 只处理 .json 文件，按文件名排序，跳过解析失败的
            val rs = runCatching {  // 单文件读取捕获异常
                context.assets.open("rules/$name").use {  // 打开 assets 输入流
                    parseRuleSetTolerant(it.bufferedReader().readText(), name, true)  // 容错解析：坏规则逐条跳过
                }
            }.getOrElse { it2 ->
                Logger.e("内置规则 $name 读取失败", it2); null  // 读取 IO 失败：显著报错但继续加载其他文件
            }
            rs?.takeIf { it.version in 1..MAX_RULE_SET_VERSION }?.let { name to it }  // 版本合法才返回：文件名→RuleSet 对
                ?: run {  // 版本不支持
                    if (rs != null) Logger.e("内置规则 $name 版本 ${rs.version} 不受支持（最高 $MAX_RULE_SET_VERSION）")
                    null  // 跳过该文件
                }
        }
    }

    /**
     * 读取指定目录下的所有规则文件。
     *
     * @param dir 规则目录（local 或 subscribed）
     * @return 解析成功的 RuleSet 列表；目录不存在或无文件返回空列表
     */
    private fun readRulesFromDir(dir: File): List<RuleSet> {  // 从目录读取规则集方法
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()  // 列出目录下所有 .json 文件
        return files.mapNotNull { file ->  // 逐文件解析，跳过失败项
            val rs = runCatching { parseRuleSetTolerant(file.readText(), file.name, false) }  // 容错解析：坏规则逐条跳过
                .getOrElse { it2 ->
                    Logger.w("规则文件 ${file.name} 读取失败", it2); null  // 读取 IO 失败：跳过但不影响其他文件
                }
            // n2：拒绝未知格式版本，防止未来/损坏文件按当前语义被误解释
            if (rs != null && rs.version !in 1..MAX_RULE_SET_VERSION) {  // 版本越界
                Logger.w("规则 ${file.name} 版本 ${rs.version} 不受支持（最高 $MAX_RULE_SET_VERSION）")  // 记录原因
                null  // 跳过
            } else {
                rs  // 正常返回
            }
        }
    }
}
