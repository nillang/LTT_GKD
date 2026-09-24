package com.ltt.gkd.data.launch // 包声明：应用打开记录所在的数据包

import android.content.Context // 导入 Context，访问应用私有目录
import com.ltt.gkd.util.Logger // 导入日志工具
import com.ltt.gkd.util.globalAdapter // 导入全局 Moshi 适配器扩展
import com.squareup.moshi.JsonClass // 导入 Moshi JsonClass 注解，生成 JSON 适配器
import kotlinx.coroutines.CoroutineScope // 导入协程作用域
import kotlinx.coroutines.Dispatchers // 导入 IO 调度器
import kotlinx.coroutines.SupervisorJob // 导入 SupervisorJob，子协程异常隔离
import kotlinx.coroutines.flow.MutableStateFlow // 导入可变 StateFlow
import kotlinx.coroutines.flow.StateFlow // 导入只读 StateFlow
import kotlinx.coroutines.flow.asStateFlow // 导入 asStateFlow 扩展
import kotlinx.coroutines.launch // 导入 launch，启动协程
import kotlinx.coroutines.sync.Mutex // 导入互斥锁
import kotlinx.coroutines.sync.withLock // 导入 withLock 扩展
import java.io.File // 导入 File，文件操作

/**
 * 单次应用打开记录。
 *
 * 记录一个应用被切到前台的时刻，以及本次打开期间小狐对它的处理结果：
 * - [STATUS_SKIPPED]：成功跳过了广告
 * - [STATUS_NOT_SKIPPED]：有规则可尝试但最终未跳过（广告未匹配上/按钮延迟出现/点击失败等）
 * - [STATUS_NO_AD]：小狐无该应用的可用规则（无专属规则且无通用兜底生效）
 *
 * @param appName 应用显示名
 * @param packageName 应用包名
 * @param status 处理结果状态（取值见伴生对象常量）
 * @param timestamp 打开时刻时间戳（毫秒）
 */
@JsonClass(generateAdapter = true) // 标记 Moshi 自动生成 JSON 适配器
data class AppLaunchRecord( // 应用打开记录数据类
    val appName: String, // 应用显示名
    val packageName: String, // 应用包名
    val status: String, // 处理结果状态：SKIPPED / NOT_SKIPPED / NO_AD
    val timestamp: Long, // 打开时刻时间戳
    val reason: String? = null // 未跳过原因（§5.38：控件树无匹配/OCR识别不到等；可空以兼容旧记录缺字段）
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
    private val adapter = globalAdapter<AppLaunchRecord>() // AppLaunchRecord 的 Moshi 适配器

    private val launchDir = File(context.filesDir, LAUNCH_DIR).apply { mkdirs() } // 打开记录目录，不存在则创建
    private val launchFile = File(launchDir, LAUNCH_FILE) // 打开记录文件路径

    private val _records = MutableStateFlow<List<AppLaunchRecord>>(emptyList()) // 内部可变 StateFlow
    /** 最近应用打开记录，按时间倒序（最新在前）。 */
    val records: StateFlow<List<AppLaunchRecord>> = _records.asStateFlow() // 对外只读 StateFlow

    init { // 初始化块
        scope.launch { load() } // 启动协程加载历史文件
    }

    /** 记录一次应用打开，初始状态为"无广告"（后续有规则/跳过时再更新）。 */
    fun onOpened(appName: String, pkg: String) { // 记录应用打开方法
        scope.launch { // 异步执行
            lock.withLock { // 加锁保证顺序
                val rec = AppLaunchRecord( // 构造打开记录
                    appName = appName.ifEmpty { pkg }, // 应用名为空回退包名
                    packageName = pkg, // 包名
                    status = STATUS_NO_AD, // 初始状态：无广告（待更新）
                    timestamp = System.currentTimeMillis() // 当前时间戳
                )
                val updated = (listOf(rec) + _records.value).take(MAX_RECORDS) // 新记录置顶并截断
                _records.value = updated // 更新 StateFlow
                appendToFile(rec) // 追加到文件
            }
        }
    }

    /** 将某包名最新一条打开记录标记为"已跳过"。 */
    fun markSkipped(pkg: String) = updateStatus(pkg, STATUS_SKIPPED, null) // 标记跳过

    /** 将某包名最新一条打开记录标记为"未跳过"，并附原因（§5.38 可观测性）。 */
    fun markNotSkipped(pkg: String, reason: String? = null) = updateStatus(pkg, STATUS_NOT_SKIPPED, reason) // 标记未跳过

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
            lock.withLock { runCatching { launchFile.writeText("") } } // 加锁清空文件
            _records.value = emptyList() // 清空 StateFlow
            Logger.i("应用打开记录已清空") // 记录日志
        }
    }

    /** 更新某包名最新一条打开记录的状态与原因（若该包名尚无记录则忽略）。 */
    private fun updateStatus(pkg: String, status: String, reason: String?) { // 内部：更新状态方法
        scope.launch { // 异步执行
            lock.withLock { // 加锁保护读改写
                val idx = _records.value.indexOfFirst { it.packageName == pkg } // 找该包名最新一条索引
                if (idx < 0) return@withLock // 无记录则忽略
                val target = _records.value[idx] // 取目标记录
                if (target.status == status) return@withLock // 已是目标状态则跳过
                if (rank(target.status) >= rank(status)) return@withLock // 状态优先级保护：禁止"已跳过"降级为"未跳过"
                val updated = _records.value.toMutableList() // 拷贝可变列表
                updated[idx] = target.copy(status = status, reason = reason) // 替换该条状态与原因
                _records.value = updated // 更新 StateFlow
                rewriteFile(updated) // 重写文件同步状态
            }
        }
    }

    /** 状态优先级：SKIPPED > NOT_SKIPPED > NO_AD，用于禁止高优先级状态被覆盖。 */
    private fun rank(status: String): Int = when (status) { // 按状态返回优先级数值
        STATUS_SKIPPED -> 2 // 已跳过优先级最高
        STATUS_NOT_SKIPPED -> 1 // 未跳过次之
        else -> 0 // 无广告最低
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

    companion object { // 静态常量
        /** 状态：已跳过广告。 */
        const val STATUS_SKIPPED = "SKIPPED" // 已跳过
        /** 状态：有规则但未跳过。 */
        const val STATUS_NOT_SKIPPED = "NOT_SKIPPED" // 未跳过
        /** 状态：无可用规则（无广告处理）。 */
        const val STATUS_NO_AD = "NO_AD" // 无广告

        private const val LAUNCH_DIR = "launch" // 打开记录目录名
        private const val LAUNCH_FILE = "launch.jsonl" // 打开记录文件名
        private const val MAX_RECORDS = 1000 // 最大保留记录数
    }
}