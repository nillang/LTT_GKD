package com.ltt.gkd.util

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock

/**
 * 前台应用解析器（方案 A：敏感界面内跳过无效修复）。
 *
 * 存在的理由：无障碍服务被系统移除后，本进程收不到任何窗口事件，
 * 无法再靠 `TYPE_WINDOW_STATE_CHANGED` 判断用户当前在哪个界面。
 * 要判断"现在是不是还在银行/设置页"，只有两条路：
 *
 * 1. **使用情况访问**（`PACKAGE_USAGE_STATS`，用户手动授予）：查 [UsageStatsManager] 的
 *    `ACTIVITY_RESUMED` 事件，服务死亡后依然准确；
 * 2. **窗口事件缓存**（[recordWindowForeground]）：由无障碍服务在活着时记录最后前台包名，
 *    仅在 [FALLBACK_FRESH_MS] 内可信——服务已死超过 60 秒就无法代表"现在"。
 *
 * 拿不到任何证据时返回 null，调用方按"不拦截"处理（宁可多修一次，不可永久不修）。
 */
object ForegroundResolver {

    /**
     * 查询 UsageEvents 的回看窗口（毫秒）。
     *
     * 取 5 分钟而非 10 秒：用户可能在设置/银行页停留很久，期间没有新的 resume 事件，
     * 窗口太短会误判"拿不到前台包名"从而失去门控效果。窗口内最后一个
     * `MOVE_TO_FOREGROUND` 等价于"最近一次进入前台的包名"。
     */
    private const val EVENT_LOOKBACK_MS = 5 * 60 * 1000L

    /** 窗口事件缓存的保鲜期（毫秒）：服务死亡后超过该时长，包名不再代表当前前台。 */
    private const val FALLBACK_FRESH_MS = 60_000L

    /** 无障碍服务记录的最后前台包名（降级信号）。 */
    @Volatile
    private var fallbackPkg: String? = null

    /** 记录时刻（elapsedRealtime，不受系统时间修改影响）。 */
    @Volatile
    private var fallbackAt: Long = 0L

    /**
     * 记录一个前台包名（由无障碍服务的窗口切换事件调用）。
     *
     * 只作为没有"使用情况访问"权限时的降级信号，随时可能过期。
     */
    fun recordWindowForeground(pkg: String) {
        if (pkg.isBlank()) return
        fallbackPkg = pkg
        fallbackAt = SystemClock.elapsedRealtime()
    }

    /**
     * 是否已获得"使用情况访问"权限。
     *
     * `PACKAGE_USAGE_STATS` 是特殊权限，只能由用户在设置中授予，
     * 用 AppOps 的 `OPSTR_GET_USAGE_STATS` 判定实际授权状态（Manifest 声明≠已授予）。
     */
    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // API 29+ 用非废弃接口（checkOpNoThrow 在 29 起标记 deprecated）
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
        }.getOrNull() ?: return false
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * 解析当前前台应用包名。
     *
     * @return 包名；无法判定（无权限且缓存过期 / 查询异常）时返回 null
     */
    fun lastForeground(context: Context): String? {
        if (hasUsageAccess(context)) {
            queryUsageForeground(context)?.let { return it }
        }
        val at = fallbackAt
        if (at > 0L && SystemClock.elapsedRealtime() - at < FALLBACK_FRESH_MS) return fallbackPkg
        return null
    }

    /** 通过 UsageEvents 取窗口内最后一个进入前台的包名；无数据/异常返回 null。 */
    private fun queryUsageForeground(context: Context): String? {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return null
        val now = System.currentTimeMillis()
        val events = runCatching { usm.queryEvents(now - EVENT_LOOKBACK_MS, now) }
            .getOrNull() ?: return null
        val event = UsageEvents.Event()
        var last: String? = null
        runCatching {
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                @Suppress("DEPRECATION") // MOVE_TO_FOREGROUND 与 ACTIVITY_RESUMED 同值，兼容 API 26+
                if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    last = event.packageName
                }
            }
        }.onFailure { Logger.w("UsageEvents 读取失败，前台判定降级", it) }
        return last
    }
}
