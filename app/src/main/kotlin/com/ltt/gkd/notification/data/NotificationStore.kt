package com.ltt.gkd.notification.data

import android.content.Context
import com.ltt.gkd.data.common.JsonlStore
import com.ltt.gkd.util.globalAdapter

/**
 * 通知历史存储：继承 [JsonlStore] 复用 JSONL 落库 + 内存 StateFlow + 7 天趋势（§5.50）。
 *
 * 通知记录模型 [NotificationRecord] 定义于 NotificationRule.kt（与规则模型同文件）。
 * 本类仅保留通知专属的统计聚合（拦截数/Top 应用）；落库/趋势/时间工具全部复用基类，
 * 消除与 SkipHistoryStore 的重复代码。
 */
class NotificationStore(context: Context) :  // 通知历史存储类（继承泛型基类）
    JsonlStore<NotificationRecord>(context, "notify", "history.jsonl", "通知历史已清空") {

    override val adapter = globalAdapter<NotificationRecord>()  // NotificationRecord 的 Moshi 适配器

    override fun timestampOf(item: NotificationRecord): Long = item.timestamp  // 时间戳提取

    /** 记录一条通知及处理结果（复用基类"置顶 + 落库"）。 */
    fun record(rec: NotificationRecord) {  // 记录一条通知方法
        appendRecord(rec)  // 复用基类追加
    }

    /** 统计指定时间戳之后的"拦截数"（SILENCED/DISMISSED，不含放行与纯记录）。 */
    fun blockedCountSince(sinceMillis: Long): Int =  // 拦截数方法
        countSince(sinceMillis) { it.action == ACTION_SILENCED || it.action == ACTION_DISMISSED }  // 复用基类计数 + 拦截谓词

    /** 统计指定时间戳之后的全部通知到达数（含放行，用于"拦截率"分母）。 */
    fun totalCountSince(sinceMillis: Long): Int = countSince(sinceMillis)  // 总到达数（无谓词）

    /** 最近 7 天每天的拦截数（复用基类趋势 + 拦截谓词），供 WeekTrendChart 直接复用。 */
    fun dailyBlocked7d(): List<Pair<String, Int>> =  // 7 天拦截趋势方法
        dailyCounts7d { it.action == ACTION_SILENCED || it.action == ACTION_DISMISSED }  // 复用基类趋势 + 拦截谓词

    /**
     * 拦截数 Top 应用排行：[(应用名, 包名, 拦截数), ...]，按拦截数降序。
     * 用于统计页"哪个 App 推送最多"，是渠道关闭建议的数据基础（N2 深化）。
     */
    fun topBlockedApps(limit: Int): List<Triple<String, String, Int>> {  // Top 应用排行方法
        return records.value  // 当前记录快照
            .filter { it.action == ACTION_SILENCED || it.action == ACTION_DISMISSED }  // 只统计拦截动作
            .groupBy { it.packageName }  // 按包名分组
            .map { (pkg, recs) -> Triple(recs.first().appName, pkg, recs.size) }  // 聚合为三元组
            .sortedByDescending { it.third }  // 按拦截数降序
            .take(limit)  // 截断至 limit
    }

    companion object {  // 静态动作字符串常量
        /** 处理结果动作字符串常量（NotificationRecord.action 取值，与 UI 展示共用）。 */
        const val ACTION_SILENCED = "SILENCED"  // 已静默取消
        const val ACTION_DISMISSED = "DISMISSED"  // 已记录并清除
        const val ACTION_LOGGED = "LOGGED"  // 仅记录（供观察类规则，不取消通知）
        const val ACTION_ADVICE = "ADVICE"  // 渠道关闭建议已触发
        const val ACTION_PASSED = "PASSED"  // 未命中规则，正常放行
    }
}
