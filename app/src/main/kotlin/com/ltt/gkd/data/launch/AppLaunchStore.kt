package com.ltt.gkd.data.launch

import android.content.Context
import com.ltt.gkd.util.Logger
import com.ltt.gkd.util.globalAdapter
import com.squareup.moshi.JsonClass
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * 单次应用打开记录。
 *
 * 记录一个应用被切到前台的时刻，以及本次打开期间小狐对它的处理结果：
 * - [STATUS_UNDETERMINED]：打开时的初始状态，处理结果尚未写入
 * - [STATUS_SKIPPED]：成功跳过了广告
 * - [STATUS_NOT_SKIPPED]：控件树出现广告特征但未能跳过
 * - [STATUS_NO_AD_CONFIRMED]：控件树无广告特征，确认本次无广告
 * - [STATUS_UNKNOWN]：无候选规则或控件树为空，不能下结论
 * - [STATUS_WHITELISTED]：应用在白名单内，本次打开未参与跳过（§5.63）
 *
 * [classifierVersion] 标记判定口径版本：1 = 旧口径（有规则即记未跳过，历史数据），
 * 2 = 广告信号判定口径。历史记录不做重新分类。
 *
 * @param appName 应用显示名
 * @param packageName 应用包名
 * @param status 处理结果状态（取值见伴生对象常量）
 * @param timestamp 打开时刻时间戳（毫秒）
 * @param reason 未跳过/无法判断的原因
 * @param classifierVersion 判定口径版本
 */
@JsonClass(generateAdapter = true) // 标记 Moshi 自动生成 JSON 适配器
data class AppLaunchRecord( // 应用打开记录数据类
    val appName: String, // 应用显示名
    val packageName: String, // 应用包名
    val status: String, // 处理结果状态
    val timestamp: Long, // 打开时刻时间戳
    val reason: String? = null, // 未跳过原因（可空以兼容旧记录缺字段）
    val classifierVersion: Int = 1 // 缺字段的旧记录默认 1（旧口径）
)

/**
 * 应用打开记录存储：文件持久化 + 内存 StateFlow。
 *
 * 每条记录对应一次"应用被切到前台"，记录其是否成功跳过/未跳过/无广告。
 * 持久化：filesDir/launch/launch.jsonl（JSON Lines，每行一条，按时间正序），
 * 内存通过 [records] 按时间倒序（最新在前）暴露。
 */
class AppLaunchStore(private val context: Context) { // 应用打开记录存储类

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO) // 内部协程作用域，IO 线程 + SupervisorJob
    private val lock = Mutex() // 读改写 + 文件写互斥锁，避免"打开→更新状态"并发竞态
    /** 历史加载完成信号：所有写操作先等它，避免 [load] 用磁盘旧列表覆盖刚产生的新记录。 */
    private val loadComplete = CompletableDeferred<Unit>()
    private val adapter = globalAdapter<AppLaunchRecord>() // AppLaunchRecord 的 Moshi 适配器

    private val launchDir = File(context.filesDir, LAUNCH_DIR).apply { mkdirs() } // 打开记录目录，不存在则创建
    private val launchFile = File(launchDir, LAUNCH_FILE) // 打开记录文件路径

    private val _records = MutableStateFlow<List<AppLaunchRecord>>(emptyList()) // 内部可变 StateFlow
    /** 最近应用打开记录，按时间倒序（最新在前）。 */
    val records: StateFlow<List<AppLaunchRecord>> = _records.asStateFlow() // 对外只读 StateFlow

    init { // 初始化块
        scope.launch { // 启动协程加载历史文件
            try {
                load()
            } finally {
                loadComplete.complete(Unit) // 无论成功失败都放行后续写入，避免永久挂起
            }
        }
    }

    /** 记录一次应用打开，初始状态为"待定"（后续按广告信号或跳过结果更新）。 */
    fun onOpened(appName: String, pkg: String) { // 记录应用打开方法
        appendOpenRecord(appName, pkg, STATUS_UNDETERMINED) // 统一走追加记录入口
    }

    /**
     * 记录一次"白名单应用被打开"（§5.63）。
     *
     * 白名单应用原本完全不进入打开记录，用户在记录页看不到它们，想放行/收回只能
     * 去应用列表逐个搜索。这里补记一条 [STATUS_WHITELISTED]，记录页即可对这类
     * 应用直接展示"加入跳过"快捷按钮。
     */
    fun onWhitelisted(appName: String, pkg: String) { // 记录白名单应用打开
        appendOpenRecord(appName, pkg, STATUS_WHITELISTED) // 状态直接标为白名单
    }

    /**
     * 追加一条打开记录（置顶 + 落盘）。
     *
     * @param appName 应用显示名（空则回退包名）
     * @param pkg 应用包名
     * @param status 本次打开记录的初始状态
     */
    private fun appendOpenRecord(appName: String, pkg: String, status: String) { // 内部：追加打开记录
        scope.launch { // 异步执行
            loadComplete.await() // 等历史加载完，避免新记录被 load() 的旧列表覆盖
            lock.withLock { // 加锁保证顺序
                val rec = AppLaunchRecord( // 构造打开记录
                    appName = appName.ifEmpty { pkg }, // 应用名为空回退包名
                    packageName = pkg, // 包名
                    status = status, // 初始状态（待定 / 白名单）
                    timestamp = System.currentTimeMillis(), // 当前时间戳
                    classifierVersion = CLASSIFIER_VERSION // 新记录使用当前口径
                )
                val updated = (listOf(rec) + _records.value).take(MAX_RECORDS) // 新记录置顶并截断
                _records.value = updated // 更新 StateFlow
                appendToFile(rec) // 追加到文件
            }
        }
    }

    /**
     * 将某包名最新一条打开记录标记为"已跳过"。
     *
     * [appName] 用于在该包名尚无打开记录时补写一条"已跳过"记录：跳过成功是事实，
     * 不能因为"打开记录缺失"（未触发切换判定/加载竞态）就把这次跳过从统计里抹掉。
     */
    fun markSkipped(pkg: String, appName: String? = null) =
        updateStatus(pkg, STATUS_SKIPPED, null, appName) // 标记跳过（缺记录时补写）

    /** 将某包名最新一条打开记录标记为"未跳过"，并附原因（§5.38 可观测性）。 */
    fun markNotSkipped(pkg: String, reason: String? = null) = updateStatus(pkg, STATUS_NOT_SKIPPED, reason) // 标记未跳过

    /** 控件树无广告特征时标记"确认无广告"。 */
    fun markNoAd(pkg: String, reason: String? = null) = updateStatus(pkg, STATUS_NO_AD_CONFIRMED, reason) // 标记无广告

    /** 无法取得控件树或没有候选规则时标记"无法判断"。 */
    fun markUnknown(pkg: String, reason: String?) = updateStatus(pkg, STATUS_UNKNOWN, reason) // 标记无法判断

    /**
     * 该包名最近一次历史打开时间戳（倒序列表里第一条该包名记录）。
     *
     * 供判断"冷启动"使用（§5.38 B2）：调用方需在本次 [onOpened] 落库**之前**读取，
     * 拿到的即"上一次"打开时间；与当前时间间隔超过阈值视为冷启动（进程可能已被回收）。
     */
    fun lastOpenAt(pkg: String): Long? = _records.value.firstOrNull { it.packageName == pkg }?.timestamp // 最近一次历史打开时间

    /** 清空打开记录。 */
    fun clear() { // 清空方法
        scope.launch { // 异步执行
            loadComplete.await() // 等加载完成，避免清空后又被 load 回填
            lock.withLock { runCatching { launchFile.writeText("") } } // 加锁清空文件
            _records.value = emptyList() // 清空 StateFlow
            Logger.i("应用打开记录已清空") // 记录日志
        }
    }

    /**
     * 更新某包名最新一条打开记录的状态与原因。
     *
     * 该包名尚无记录时：传了 [appName] 就补写一条（[STATUS_SKIPPED] 必经此路径，
     * 保证"跳过成功一定有记录"）；未传则维持旧行为忽略。
     */
    private fun updateStatus(pkg: String, status: String, reason: String?, appName: String? = null) { // 内部：更新状态方法
        scope.launch { // 异步执行
            loadComplete.await() // 等历史加载完，避免覆盖/丢失新记录
            lock.withLock { // 加锁保护读改写
                val idx = _records.value.indexOfFirst { it.packageName == pkg } // 找该包名最新一条索引
                if (idx < 0) { // 无记录：跳过成功必须可追溯，补写一条
                    if (appName == null) return@withLock // 非补写场景保持忽略
                    val rec = AppLaunchRecord( // 构造补写记录
                        appName = appName.ifEmpty { pkg }, // 应用名为空回退包名
                        packageName = pkg, // 包名
                        status = status, // 本次结论
                        timestamp = System.currentTimeMillis(), // 结论落盘时刻
                        reason = reason, // 原因
                        classifierVersion = CLASSIFIER_VERSION // 当前口径
                    )
                    _records.value = (listOf(rec) + _records.value).take(MAX_RECORDS) // 置顶并截断
                    appendToFile(rec) // 追加到文件
                    Logger.i("补写开屏记录 status=$status($pkg)：该包名此前没有打开记录") // 保留可观测性
                    return@withLock // 补写完成
                }
                val target = _records.value[idx] // 取目标记录
                if (target.status == status && target.classifierVersion == CLASSIFIER_VERSION) return@withLock // 已是最新结论则跳过
                if (rank(target.status) >= rank(status)) return@withLock // 禁止降级：已跳过/未跳过不会被"无广告/无法判断"覆盖
                val updated = _records.value.toMutableList() // 拷贝可变列表
                updated[idx] = target.copy( // 替换该条状态与原因
                    status = status, // 新状态
                    reason = reason, // 新原因
                    classifierVersion = CLASSIFIER_VERSION // 分类已按新口径
                )
                _records.value = updated // 更新 StateFlow
                scheduleRewrite() // 合并写盘（避免每次状态变更都全量重写）
            }
        }
    }

    /** 状态优先级：SKIPPED > NOT_SKIPPED > UNKNOWN > NO_AD_CONFIRMED > UNDETERMINED/WHITELISTED，用于禁止结论降级。 */
    private fun rank(status: String): Int = when (status) { // 按状态返回优先级数值
        STATUS_SKIPPED -> 4 // 已跳过优先级最高
        STATUS_NOT_SKIPPED -> 3 // 未跳过次之
        STATUS_UNKNOWN -> 2 // 无法判断
        STATUS_NO_AD_CONFIRMED, STATUS_NO_AD -> 1 // 无广告（含旧口径）
        else -> 0 // 待定 / 白名单（可被任何处理结论覆盖）
    }

    private suspend fun load() { // 加载记录文件方法
        val list = runCatching { // 捕获读取异常
            if (!launchFile.exists()) return@runCatching emptyList() // 文件不存在返回空
            launchFile.useLines { seq -> // 按行读取文件
                seq.mapNotNull { line -> // 逐行解析
                    line.takeIf { it.isNotBlank() }?.let { // 跳过空行
                        runCatching { adapter.fromJson(it) }.getOrNull() // 解析，失败返回 null
                    }
                }.toList() // 转列表
            }
        }.getOrElse { // 异常分支
            Logger.w("加载应用打开记录失败", it); emptyList() // 记录警告并返回空
        }
        _records.value = list.sortedByDescending { it.timestamp }.take(MAX_RECORDS) // 倒序并截断
    }

    private suspend fun appendToFile(rec: AppLaunchRecord) { // 追加记录到文件方法
        runCatching { // 捕获写入异常
            launchFile.appendText(adapter.toJson(rec) + "\n") // 追加一行 JSON
        }.onFailure { Logger.w("写入应用打开记录失败", it) } // 异常记录警告
    }

    private suspend fun rewriteFile(list: List<AppLaunchRecord>) { // 重写整个文件方法
        runCatching { // 捕获写入异常
            // list 为倒序（最新在前），reversed 后转为正序写入文件，与 appendToFile 保持一致
            launchFile.writeText(list.reversed().joinToString("\n") { adapter.toJson(it) } + "\n") // 正序拼接写入
        }.onFailure { Logger.w("重写应用打开记录失败", it) } // 异常记录警告
    }

    /** 是否已有排队中的重写任务（合并同一批状态变更，避免每条都全量重写）。 */
    private var rewriteQueued = false

    /**
     * 合并连续的状态更新：一次打开通常会先记"待定"、再记"已跳过/未跳过"，
     * 逐条都全量重写 1000 行文件代价过高；这里延迟合并成一次写入。
     */
    private fun scheduleRewrite() {
        if (rewriteQueued) return
        rewriteQueued = true
        scope.launch {
            delay(REWRITE_DEBOUNCE_MS)
            lock.withLock {
                rewriteQueued = false
                rewriteFile(_records.value)
            }
        }
    }

    companion object { // 静态常量
        /** 状态：已跳过广告。 */
        const val STATUS_SKIPPED = "SKIPPED" // 已跳过
        /** 状态：有广告特征但未跳过。 */
        const val STATUS_NOT_SKIPPED = "NOT_SKIPPED" // 未跳过
        /** 状态：确认无广告。 */
        const val STATUS_NO_AD_CONFIRMED = "NO_AD_CONFIRMED" // 无广告
        /** 状态：无法判断（无规则/控件树为空）。 */
        const val STATUS_UNKNOWN = "UNKNOWN" // 无法判断
        /** 状态：打开时的初始值，尚未写入结论。 */
        const val STATUS_UNDETERMINED = "UNDETERMINED" // 待定
        /** 状态：应用在白名单内，本次打开不参与跳过（§5.63）。 */
        const val STATUS_WHITELISTED = "WHITELISTED" // 白名单
        /** 旧口径"无可用规则"，仅用于读取历史记录。 */
        const val STATUS_NO_AD = "NO_AD" // 旧口径无广告

        /** 当前判定口径版本；历史记录保持 1，不重分类。 */
        const val CLASSIFIER_VERSION = 2

        private const val LAUNCH_DIR = "launch" // 打开记录目录名
        private const val LAUNCH_FILE = "launch.jsonl" // 打开记录文件名
        private const val MAX_RECORDS = 1000 // 最大保留记录数
        /** 状态更新的写盘合并窗口（毫秒）。 */
        private const val REWRITE_DEBOUNCE_MS = 300L
    }
}
