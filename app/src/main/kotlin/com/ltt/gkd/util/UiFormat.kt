package com.ltt.gkd.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * UI 展示格式化工具（§5.51 提取，跳过记录页/拦截记录页/首页共用）。
 *
 * 消除 HistoryScreen / NotificationRecordScreen / HomeScreen 三处重复的
 * 相对时间与千分位格式化逻辑。
 */

/** 将时间戳格式化为相对时间文案（刚刚 / N分钟前 / N小时前 / MM-dd）。 */
fun relativeTime(ts: Long): String {  // 相对时间格式化
    val diff = System.currentTimeMillis() - ts  // 计算时间差
    return when {  // 按差值分支
        diff < 60_000 -> "刚刚"  // 1 分钟内
        diff < 3_600_000 -> "${diff / 60_000}分钟前"  // 1 小时内
        diff < 86_400_000 -> "${diff / 3_600_000}小时前"  // 1 天内
        else -> SimpleDateFormat("MM-dd", Locale.US).format(Date(ts))  // 超过 1 天显示月-日
    }
}

/** 数字千分位格式化：1247 -> "1,247"。 */
fun formatNumber(n: Int): String =  // 千分位格式化
    n.toString().reversed().chunked(3).joinToString(",").reversed()  // 反转→分块→逗号→再反转
