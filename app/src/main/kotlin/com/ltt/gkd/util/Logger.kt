package com.ltt.gkd.util

import android.content.Context
import android.util.Log
import com.ltt.gkd.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 唯一日志入口。
 *
 * 设计约束：
 * - 业务代码不得直接调用 `android.util.Log`（级别语义与落盘策略只允许在这里定义）。
 * - 文件写入走有界 Channel，队列满时丢弃最旧条目而不是无限堆积内存。
 * - 按天滚动，且每次跨天写入与启动时都执行保留清理；不再只在进程启动清一次。
 * - E 级同步落盘：崩溃前最后一条错误不会丢在队列里；代价是错误路径阻塞几毫秒。
 *
 * 隐私：本类不记录通知正文/OCR 文本等原始内容，调用方需先经 [PrivacyRedaction] 摘要。
 */
object Logger {

    private const val TAG = "LTT_GKD"
    private const val MAX_MEM_BUFFER = 1000
    private const val MAX_QUEUE = 10_000
    private const val RETAIN_DAYS = 7
    private const val MAX_TOTAL_BYTES = 50L * 1024 * 1024
    private const val MAX_FILE_BYTES = 10L * 1024 * 1024
    private const val DROP_REPORT_INTERVAL_MS = 60_000L
    private const val LOG_DIR = "logs"
    private const val LOG_PREFIX = "ltt_"
    private const val LOG_SUFFIX = ".log"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeChannel = Channel<LogEntry>(capacity = MAX_QUEUE)

    /** 文件锁同时保护异步写入与 E 级同步写入，避免两套锁竞争。 */
    private val fileLock = ReentrantLock()

    private val seq = AtomicInteger(0)
    private val memBuffer = ArrayDeque<LogEntry>()
    private val sampledAt = ConcurrentHashMap<String, Long>()
    private val dropped = AtomicInteger(0)
    private val lastDropReportAt = AtomicLong(0)
    private val dayFormat = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.US)
    private val lineFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var verbose: Boolean = false

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var lastDay: String = ""

    /** 消费循环任务引用，仅供测试重置时停止旧循环（生产只在 init 创建一次）。 */
    private var consumerJob: Job? = null

    /** 当前正在写入的文件（按天基础文件或滚动分卷），只在 fileLock 内读写。 */
    private var activeFile: File? = null
    private var rotationIndex = 0

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
            appContext = context.applicationContext
            scope.launch { verbose = App.get().settings.logEnabled.first() }
            consumerJob = scope.launch {
                val contextRef = context.applicationContext
                val dir = logDir(contextRef)
                fileLock.withLock { cleanupOldLogs(dir, System.currentTimeMillis(), RETAIN_DAYS) }
                // 消费循环只负责落盘：内存缓冲已在 emit/e 中写入一次，
                // 此处再写会导致同一条日志以相同 seq 出现两次（日志页 LazyColumn key 冲突崩溃）
                for (entry in writeChannel) {
                    // 与 E 级同步写入共用同一把文件锁：两路都会改 lastDay/activeFile/rotationIndex
                    fileLock.withLock { writeEntry(contextRef, entry) }
                }
            }
        }
    }

    fun refresh(enabled: Boolean) {
        verbose = enabled
    }

    // -------- 业务 API --------

    fun v(msg: String, t: Throwable? = null) {
        if (verbose) emit(Level.V, msg, t)
    }

    fun d(msg: String, t: Throwable? = null) {
        if (verbose) emit(Level.D, msg, t)
    }

    fun i(msg: String, t: Throwable? = null) = emit(Level.I, msg, t)

    fun w(msg: String, t: Throwable? = null) = emit(Level.W, msg, t)

    /** 真实故障专用；同步落盘，保证崩溃前可读。 */
    fun e(msg: String, t: Throwable? = null) {
        val entry = LogEntry(seq.incrementAndGet(), System.currentTimeMillis(), Level.E, format(msg, t))
        addToMemBuffer(entry)
        val ctx = appContext
        if (ctx == null) {
            writeChannel.trySend(entry)
            return
        }
        fileLock.withLock { writeEntry(ctx, entry) }
    }

    /**
     * 结构化事件：`event=<name> key=value ...`，便于按事件名聚合计数。
     *
     * @param level 事件级别；E 仅真实故障
     * @param name 事件名（如 listener_disconnected）
     * @param fields 关键字段（值会被压成单行并截断）
     */
    fun event(level: Level, name: String, vararg fields: Pair<String, Any?>) {
        if (level == Level.V || level == Level.D) {
            if (!verbose) return
        }
        val content = buildString {
            append("event=").append(name)
            fields.forEach { (key, value) ->
                append(' ').append(key).append('=').append(sanitize(value))
            }
        }
        emit(level, content, null)
    }

    /**
     * 高频路径采样：同一 [key] 在 [intervalMs] 内最多输出一条 D 级日志。
     *
     * 用于"忽略系统界面"这类每事件都会触发的路径：保留可观测性，又不产生刷屏。
     *
     * @return 本次是否实际输出
     */
    fun sampled(key: String, intervalMs: Long, msg: String): Boolean {
        if (!verbose) return false
        val now = System.currentTimeMillis()
        val last = sampledAt[key]
        if (last != null && now - last < intervalMs) return false
        sampledAt[key] = now
        emit(Level.D, msg, null)
        return true
    }

    fun snapshot(): List<LogEntry> = synchronized(memBuffer) {
        // 按 seq 去重：历史版本曾因消费循环重复入缓冲，导致日志页 LazyColumn 重复 key 崩溃。
        // 即使未来再有重复写入路径，快照层也不会把重复 key 交给 UI。
        memBuffer.distinctBy { it.seq }
    }

    fun logDir(context: Context): File = File(context.filesDir, LOG_DIR).apply { mkdirs() }

    fun listLogFiles(context: Context): List<File> =
        logDir(context).listFiles { f -> f.name.endsWith(LOG_SUFFIX) }
            ?.sortedBy { it.name }
            ?: emptyList()

    fun clear(context: Context) {
        synchronized(memBuffer) { memBuffer.clear() }
        sampledAt.clear()
        dropped.set(0)
        scope.launch {
            fileLock.withLock {
                logDir(context).listFiles { f -> f.name.endsWith(LOG_SUFFIX) }?.forEach { it.delete() }
                lastDay = ""
                activeFile = null
                rotationIndex = 0
            }
        }
    }

    /** 队列满被丢弃的日志条数，供诊断包展示；正常量级下应为 0。 */
    fun droppedCount(): Int = dropped.get()

    /**
     * 仅测试使用：停止消费循环并允许用新的 Context 重新 [init]。
     *
     * Robolectric 同一 JVM 内多个测试类共享单例，若不重置会继续写入上一个测试的临时目录。
     */
    internal fun resetForTest() {
        synchronized(this) {
            consumerJob?.cancel()
            consumerJob = null
            initialized = false
            appContext = null
            lastDay = ""
            activeFile = null
            rotationIndex = 0
        }
    }

    // -------- 内部实现 --------

    private fun emit(level: Level, msg: String, t: Throwable?) {
        val entry = LogEntry(seq.incrementAndGet(), System.currentTimeMillis(), level, format(msg, t))
        addToMemBuffer(entry)
        if (writeChannel.trySend(entry).isFailure) reportDrop()
    }

    /** 队列满时计数，并每 [DROP_REPORT_INTERVAL_MS] 落一条 W 汇总，避免丢弃完全不可见。 */
    private fun reportDrop() {
        val count = dropped.incrementAndGet()
        val now = System.currentTimeMillis()
        val last = lastDropReportAt.get()
        if (now - last < DROP_REPORT_INTERVAL_MS || !lastDropReportAt.compareAndSet(last, now)) {
            return
        }
        val summary = LogEntry(seq.incrementAndGet(), now, Level.W, "日志队列已满，累计丢弃 $count 条")
        addToMemBuffer(summary)
        val ctx = appContext ?: return
        fileLock.withLock { writeEntry(ctx, summary) }
    }

    private fun format(msg: String, t: Throwable?): String {
        if (t == null) return msg
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return "$msg\n${sw}"
    }

    private fun sanitize(value: Any?): String {
        val raw = value?.toString() ?: "null"
        return raw.replace('\n', ' ').replace('\r', ' ').take(80)
    }

    private fun addToMemBuffer(entry: LogEntry) {
        synchronized(memBuffer) {
            memBuffer.addLast(entry)
            while (memBuffer.size > MAX_MEM_BUFFER) memBuffer.removeFirst()
        }
    }

    private fun writeEntry(context: Context, entry: LogEntry) {
        val dir = logDir(context)
        val day = dayFormat.format(Instant.ofEpochMilli(entry.timestamp).atZone(ZoneId.systemDefault()))
        if (day != lastDay) {
            lastDay = day
            activeFile = File(dir, "$LOG_PREFIX$day$LOG_SUFFIX")
            rotationIndex = 0
            cleanupOldLogs(dir, entry.timestamp, RETAIN_DAYS)
        }
        var file = activeFile ?: File(dir, "$LOG_PREFIX$day$LOG_SUFFIX").also { activeFile = it }
        try {
            val lineTime = lineFormat.format(Instant.ofEpochMilli(entry.timestamp).atZone(ZoneId.systemDefault()))
            file.appendText("$lineTime ${entry.level.tag} ${entry.message}\n")
            if (file.length() > MAX_FILE_BYTES) {
                // 单文件超限时滚动到分卷（ltt_YYYYMMDD_2.log…），不删除已写内容
                rotationIndex++
                file = File(dir, "$LOG_PREFIX${day}_$rotationIndex$LOG_SUFFIX")
                activeFile = file
            }
        } catch (e: Exception) {
            Log.w(TAG, "日志写入失败", e)
        }
    }

    /**
     * 清理过期日志与超量日志。
     *
     * 按文件名日期判断（不依赖 mtime，拷贝/恢复后依然正确）；保留天数内最新的文件优先保留。
     * `internal` 以便单元测试直接验证"跨天真的清理"，而不是只看启动时一次。
     */
    internal fun cleanupOldLogs(dir: File, nowMillis: Long, retainDays: Int = RETAIN_DAYS) {
        val cutoff = nowMillis - retainDays.toLong() * 24 * 60 * 60 * 1000
        val files = dir.listFiles { f -> f.name.endsWith(LOG_SUFFIX) } ?: return
        files.forEach { file ->
            // 文件名可能是 ltt_YYYYMMDD.log 或 ltt_YYYYMMDD_2.log，取日期前缀
            val date = parseDay(
                file.name.substringAfter(LOG_PREFIX).substringBefore('_').substringBefore(LOG_SUFFIX)
            )
            if (date == null || date < cutoff) file.delete()
        }
        // 保留策略之外再加总量上限，防止单日异常刷屏把磁盘写满
        var remaining = dir.listFiles { f -> f.name.endsWith(LOG_SUFFIX) }?.sortedBy { it.name } ?: return
        var total = remaining.sumOf { it.length() }
        while (total > MAX_TOTAL_BYTES && remaining.isNotEmpty()) {
            val oldest = remaining.first()
            total -= oldest.length()
            oldest.delete()
            remaining = remaining.drop(1)
        }
    }

    private fun parseDay(day: String): Long? = try {
        LocalDate.parse(day, dayFormat)
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
    } catch (e: Exception) {
        null
    }

    enum class Level(val tag: String) {
        V("V"), D("D"), I("I"), W("W"), E("E")
    }

    data class LogEntry(
        val seq: Int,
        val timestamp: Long,
        val level: Level,
        val message: String
    )
}
