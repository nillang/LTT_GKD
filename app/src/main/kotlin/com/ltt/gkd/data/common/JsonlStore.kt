package com.ltt.gkd.data.common

import android.content.Context
import com.ltt.gkd.util.Logger
import com.squareup.moshi.JsonAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * JSONL 历史存储泛型基类。
 *
 * 存储改为分段追加：`<base>_0.jsonl`、`<base>_1.jsonl`...，每段最多 [SEGMENT_RECORDS] 行，
 * 最多保留 [MAX_SEGMENTS] 段。旧实现每次达到 1000 条就重写整文件，历史增长后
 * 频繁全量重写会造成 IO 抖动；分段后只在跨段时新建文件，不再重写历史。
 *
 * 兼容：首次启动时把旧的单文件 `<fileName>` 迁移为段 0，不丢历史。
 */
abstract class JsonlStore<T>(
    private val context: Context,
    private val dirName: String,
    private val fileName: String,
    private val clearLog: String
) {

    protected abstract val adapter: JsonAdapter<T>

    protected abstract fun timestampOf(item: T): Long

    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()
    private val dir = File(context.filesDir, dirName).apply { mkdirs() }
    private val baseName = fileName.substringBeforeLast('.')
    private val legacyFile = File(dir, fileName)

    private var currentSegment = 0
    private var currentLines = 0
    private var loaded = false

    private val _records = MutableStateFlow<List<T>>(emptyList())
    /** 最近记录，按时间倒序（最新在前）。 */
    val records: StateFlow<List<T>> = _records.asStateFlow()

    init {
        scope.launch { writeLock.withLock { if (!loaded) loadInternal() } }
    }

    /** 追加一条记录：新记录置顶 + 截断内存上限 + 追加落盘。返回 Job 便于测试等待。 */
    protected fun appendRecord(item: T): Job = scope.launch {
        writeLock.withLock {
            ensureLoaded()
            _records.value = (listOf(item) + _records.value).take(MAX_RECORDS)
            runCatching {
                val file = segmentFile(currentSegment)
                file.appendText(adapter.toJson(item) + "\n")
                currentLines++
                if (currentLines >= SEGMENT_RECORDS) {
                    currentSegment++
                    currentLines = 0
                }
                pruneSegments()
            }.onFailure { Logger.w("写入历史失败", it) }
        }
    }

    /** 清空历史（清理即删，隐私红线）。返回 Job 便于测试等待落盘完成。 */
    fun clear(): Job = scope.launch {
        writeLock.withLock {
            runCatching {
                allSegmentFiles().forEach { it.delete() }
                legacyFile.delete()
            }
            _records.value = emptyList()
            currentSegment = 0
            currentLines = 0
            loaded = true
            Logger.i(clearLog)
        }
    }

    fun countSince(sinceMillis: Long, predicate: (T) -> Boolean = { true }): Int =
        _records.value.count { it.let(predicate) && timestampOf(it) >= sinceMillis }

    fun dailyCounts7d(predicate: (T) -> Boolean = { true }): List<Pair<String, Int>> {
        val todayStart = startOfToday()
        val recs = _records.value
        return (6 downTo 0).map { daysAgo ->
            val dayStart = todayStart - daysAgo * 24L * 3600 * 1000
            val dayEnd = dayStart + 24L * 3600 * 1000
            val label = SimpleDateFormat("MM/dd", Locale.getDefault()).format(Date(dayStart))
            val count = recs.count { it.let(predicate) && timestampOf(it) >= dayStart && timestampOf(it) < dayEnd }
            label to count
        }
    }

    fun startOfToday(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun startOfWeek(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, -(get(Calendar.DAY_OF_WEEK) + 5) % 7)
    }.timeInMillis

    fun startOfMonth(): Long = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** 测试辅助：等待初始化加载完成。 */
    internal suspend fun awaitLoaded() = writeLock.withLock { ensureLoaded() }

    private fun ensureLoaded() {
        if (!loaded) loadInternal()
    }

    private fun loadInternal() {
        runCatching { migrateLegacy() } // 迁移不阻塞加载，失败时仍尝试读现有段
        val list = ArrayList<T>()
        allSegmentFiles().forEach { file -> readFile(file, list) }
        _records.value = list.sortedByDescending { timestampOf(it) }.take(MAX_RECORDS)
        val segments = allSegmentFiles()
        val maxIndex = segments.lastOrNull()?.let { segmentIndex(it) } ?: 0
        currentSegment = maxIndex
        currentLines = countLines(segmentFile(currentSegment))
        if (currentLines >= SEGMENT_RECORDS) {
            currentSegment++
            currentLines = 0
        }
        loaded = true
    }

    private fun migrateLegacy() {
        if (!legacyFile.exists()) return
        val first = segmentFile(0)
        if (!first.exists()) {
            if (!legacyFile.renameTo(first)) {
                first.writeText(legacyFile.readText())
                legacyFile.delete()
            }
        } else {
            first.appendText(legacyFile.readText())
            legacyFile.delete()
        }
    }

    private fun readFile(file: File, out: MutableList<T>) {
        runCatching {
            file.useLines { seq ->
                seq.mapNotNull { line ->
                    line.takeIf { it.isNotBlank() }?.let { runCatching { adapter.fromJson(it) }.getOrNull() }
                }.forEach { out.add(it) }
            }
        }.onFailure { Logger.w("加载历史失败：${file.name}", it) }
    }

    private fun countLines(file: File): Int = runCatching {
        if (file.exists()) file.useLines { it.count { line -> line.isNotBlank() } } else 0
    }.getOrDefault(0)

    private fun pruneSegments() {
        val segments = allSegmentFiles()
        while (segments.size > MAX_SEGMENTS) {
            segments.first().delete()
            return pruneSegments()
        }
    }

    private fun segmentFile(index: Int): File = File(dir, "${baseName}_$index.jsonl")

    private fun segmentIndex(file: File): Int? {
        val prefix = "${baseName}_"
        if (!file.name.startsWith(prefix) || !file.name.endsWith(".jsonl")) return null
        return file.name.removePrefix(prefix).removeSuffix(".jsonl").toIntOrNull()
    }

    private fun allSegmentFiles(): List<File> =
        dir.listFiles { f -> f.name.startsWith("${baseName}_") && f.name.endsWith(".jsonl") }
            ?.sortedBy { segmentIndex(it) ?: Int.MAX_VALUE }
            ?: emptyList()

    companion object {
        /** 内存最大保留记录数。 */
        protected const val MAX_RECORDS = 1000

        /** 单个分段最大行数；跨段时新建文件而不是重写历史。 */
        internal const val SEGMENT_RECORDS = 1000

        /** 最多保留的分段数（约 5000 条原始记录）。 */
        internal const val MAX_SEGMENTS = 5
    }
}
