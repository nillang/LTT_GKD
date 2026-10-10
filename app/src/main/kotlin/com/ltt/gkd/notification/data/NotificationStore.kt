package com.ltt.gkd.notification.data  // 声明包名，通知管理数据层所在的包

import android.content.Context  // 导入 Context 类，访问 filesDir
import com.ltt.gkd.util.Logger  // 导入日志工具类（只记包名+渠道+动作，隐私红线见 §10.3）
import com.ltt.gkd.util.globalAdapter  // 导入全局 Moshi 适配器扩展
import kotlinx.coroutines.CoroutineScope  // 导入协程作用域
import kotlinx.coroutines.Dispatchers  // 导入协程调度器
import kotlinx.coroutines.SupervisorJob  // 导入 SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow  // 导入可变 StateFlow
import kotlinx.coroutines.flow.StateFlow  // 导入只读 StateFlow
import kotlinx.coroutines.flow.asStateFlow  // 导入 asStateFlow 扩展
import kotlinx.coroutines.launch  // 导入 launch，启动协程
import kotlinx.coroutines.sync.Mutex  // 导入互斥锁
import kotlinx.coroutines.sync.withLock  // 导入 withLock 扩展
import java.io.File  // 导入 File 类
import java.text.SimpleDateFormat  // 导入日期格式化
import java.util.Calendar  // 导入 Calendar 类，用于时间计算
import java.util.Date  // 导入 Date 类
import java.util.Locale  // 导入区域设置

/**
 * 通知历史存储：文件持久化 + 内存 StateFlow（复用 SkipHistoryStore 模式，§10.3）。
 *
 * 职责：
 * - 落库每一条到达的通知及处理结果（含被静默的——统计"拦截了多少"的核心数据源）
 * - 按天/按包统计聚合（7 天趋势、Top 应用排行，供 UI 图表）
 * - "找回误删通知"：历史页展示标题/正文（仅本地，隐私红线见 [NotificationRecord]）
 *
 * 持久化：filesDir/notify/history.jsonl（JSON Lines，每行一条），
 * 内存保留最近 [MAX_RECORDS] 条，按时间倒序通过 [records] 暴露。
 */
class NotificationStore(context: Context) {  // 通知历史存储类

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)  // 内部协程作用域，IO 线程 + SupervisorJob
    private val writeLock = Mutex()  // 写文件互斥锁，避免并发写入
    private val adapter = globalAdapter<NotificationRecord>()  // NotificationRecord 的 Moshi 适配器

    private val historyDir = File(context.filesDir, NOTIFY_DIR).apply { mkdirs() }  // 通知历史目录，不存在则创建
    private val historyFile = File(historyDir, HISTORY_FILE)  // 通知历史文件路径

    private val _records = MutableStateFlow<List<NotificationRecord>>(emptyList())  // 内部可变 StateFlow
    /** 最近通知记录，按时间倒序（最新在前）。 */
    val records: StateFlow<List<NotificationRecord>> = _records.asStateFlow()  // 对外只读 StateFlow

    init {  // 初始化块
        scope.launch { load() }  // 启动协程加载历史文件
    }

    /**
     * 记录一条通知及处理结果。
     *
     * [action] 语义（与 [NotificationRecord.action] 一致）：
     * SILENCED（已静默取消）/ DISMISSED（已清除）/ LOGGED（仅记录）/ ADVICE（渠道建议已触发）/ PASSED（未命中规则，正常放行）。
     */
    fun record(rec: NotificationRecord) {  // 记录一条通知方法
        scope.launch {  // 启动协程异步更新
            val updated = (listOf(rec) + _records.value).take(MAX_RECORDS)  // 新记录置顶并截断至最大数量
            _records.value = updated  // 更新 StateFlow
            appendToFile(rec)  // 追加到文件
        }
    }

    /** 清空历史（清理即删，无云端回收站，隐私红线 §10.3）。 */
    fun clear() {  // 清空历史方法
        scope.launch {  // 启动协程异步清空
            writeLock.withLock { runCatching { historyFile.writeText("") } }  // 加锁清空文件
            _records.value = emptyList()  // 清空 StateFlow
            Logger.i("通知历史已清空")  // 输出信息日志（不含任何通知内容）
        }
    }

    /** 统计指定时间戳之后的"拦截数"（SILENCED/DISMISSED，不含放行与纯记录）。 */
    fun blockedCountSince(sinceMillis: Long): Int =  // 统计指定时间后的拦截数方法
        _records.value.count { it.timestamp >= sinceMillis && (it.action == ACTION_SILENCED || it.action == ACTION_DISMISSED) }  // 计数满足条件的记录

    /** 统计指定时间戳之后的全部通知到达数（含放行，用于"拦截率"分母）。 */
    fun totalCountSince(sinceMillis: Long): Int =  // 统计指定时间后的总到达数方法
        _records.value.count { it.timestamp >= sinceMillis }  // 计数满足条件的记录

    /**
     * 最近 7 天每天的拦截数（含今天），返回 [(日期标签, 计数), ...]。
     * 日期标签格式为 "MM/dd"，索引 0 = 6 天前，索引 6 = 今天。
     * 与 SkipHistoryStore.dailyCounts7d 同构，供 WeekTrendChart 直接复用。
     */
    fun dailyBlocked7d(): List<Pair<String, Int>> {  // 最近 7 天每日拦截数方法
        val cal = Calendar.getInstance().apply {  // 取今日 0 点
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)  // 时分置 0
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)  // 秒毫秒置 0
        }
        val todayStart = cal.timeInMillis  // 今天 0 点时间戳
        val recs = _records.value  // 当前记录快照
        return (6 downTo 0).map { daysAgo ->  // 从 6 天前到今天
            val dayStart = todayStart - daysAgo * 24L * 3600 * 1000  // 那天 0 点
            val dayEnd = dayStart + 24L * 3600 * 1000  // 那天结束
            val label = SimpleDateFormat("MM/dd", Locale.getDefault()).format(Date(dayStart))  // 日期标签
            val count = recs.count {  // 那天的拦截数
                it.timestamp >= dayStart && it.timestamp < dayEnd &&  // 时间落在当天
                        (it.action == ACTION_SILENCED || it.action == ACTION_DISMISSED)  // 且为拦截动作
            }
            label to count  // 标签与计数配对
        }
    }

    /**
     * 拦截数 Top 应用排行：[(应用名, 包名, 拦截数), ...]，按拦截数降序。
     * 用于统计页"哪个 App 推送最多"，是渠道关闭建议的数据基础（N2 深化）。
     */
    fun topBlockedApps(limit: Int): List<Triple<String, String, Int>> {  // Top 应用排行方法
        return _records.value  // 当前记录快照
            .filter { it.action == ACTION_SILENCED || it.action == ACTION_DISMISSED }  // 只统计拦截动作
            .groupBy { it.packageName }  // 按包名分组
            .map { (pkg, recs) -> Triple(recs.first().appName, pkg, recs.size) }  // 聚合为三元组（应用名取组内首条）
            .sortedByDescending { it.third }  // 按拦截数降序
            .take(limit)  // 截断至 limit
    }

    /** 今日 0 点时间戳（与 SkipHistoryStore.startOfToday 同构）。 */
    fun startOfToday(): Long = Calendar.getInstance().apply {  // 取今日 0 点时间戳
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)  // 时分置 0
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)  // 秒毫秒置 0
    }.timeInMillis  // 返回时间戳

    /** 本周开始时间戳（周一 0 点，与 SkipHistoryStore.startOfWeek 同构）。 */
    fun startOfWeek(): Long = Calendar.getInstance().apply {  // 取本周一 0 点时间戳
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)  // 时分置 0
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)  // 秒毫秒置 0
        add(Calendar.DAY_OF_YEAR, -(get(Calendar.DAY_OF_WEEK) + 5) % 7)  // 回退到周一
    }.timeInMillis  // 返回时间戳

    private suspend fun load() {  // 加载历史文件方法
        val list = runCatching {  // 捕获读取异常
            if (!historyFile.exists()) return@runCatching emptyList()  // 文件不存在返回空
            historyFile.useLines { seq ->  // 按行读取文件
                seq.mapNotNull { line ->  // 逐行解析
                    line.takeIf { it.isNotBlank() }?.let {  // 跳过空行
                        runCatching { adapter.fromJson(it) }.getOrNull()  // 解析为记录，失败返回 null
                    }
                }.toList()  // 转列表
            }
        }.getOrElse {  // 异常分支
            Logger.w("加载通知历史失败", it); emptyList()  // 输出警告并返回空列表
        }
        _records.value = list.sortedByDescending { it.timestamp }.take(MAX_RECORDS)  // 按时间倒序并截断
    }

    private suspend fun appendToFile(rec: NotificationRecord) {  // 追加记录到文件方法
        writeLock.withLock {  // 加锁避免并发写
            runCatching {  // 捕获写入异常
                historyFile.appendText(adapter.toJson(rec) + "\n")  // 追加一行 JSON
                // 超量时重写文件（截断最旧记录）
                if (_records.value.size >= MAX_RECORDS) {  // 内存列表超量
                    historyFile.writeText(  // 重写文件
                        _records.value.reversed().joinToString("\n") { adapter.toJson(it) } + "\n"  // 按时间正序拼接
                    )
                }
            }.onFailure { Logger.w("写入通知历史失败", it) }  // 异常输出警告
        }
    }

    companion object {  // 静态常量与动作字符串
        private const val NOTIFY_DIR = "notify"  // 通知数据目录名（与跳过历史 history/ 平级）
        private const val HISTORY_FILE = "history.jsonl"  // 通知历史文件名
        private const val MAX_RECORDS = 1000  // 最大保留记录数

        /** 处理结果动作字符串常量（NotificationRecord.action 取值，与 UI 展示共用）。 */
        const val ACTION_SILENCED = "SILENCED"  // 已静默取消
        const val ACTION_DISMISSED = "DISMISSED"  // 已记录并清除
        const val ACTION_LOGGED = "LOGGED"  // 仅记录（观察模式）
        const val ACTION_ADVICE = "ADVICE"  // 渠道关闭建议已触发
        const val ACTION_PASSED = "PASSED"  // 未命中规则，正常放行
    }
}
