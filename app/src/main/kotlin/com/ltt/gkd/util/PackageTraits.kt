package com.ltt.gkd.util

import android.content.Context
import android.content.Intent
import java.util.concurrent.ConcurrentHashMap

/**
 * 应用特征查询（2026-12-04，跨品牌通用判定的共同依赖），结果按进程缓存。
 *
 * - 桌面程序：响应 HOME 的应用（各品牌桌面包名不同，不写死）；
 * - 桌面入口：有 LAUNCHER 图标。系统浮层（控制中心、指纹/人脸、侧边栏、来电界面等）都没有。
 */
object PackageTraits {
    @Volatile private var homes: Set<String>? = null
    @Volatile private var emptyLogged = false
    private val launcherCache = ConcurrentHashMap<String, Boolean>()

    fun isHome(context: Context, pkg: String): Boolean {
        val set = homes ?: runCatching {
            context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                .mapNotNull { it.activityInfo?.packageName }.toSet()
        }.getOrDefault(emptySet()).also {
            // 查询失败或为空时不缓存，下次重查：空集合会让桌面被永久当成浮层（2026-12-04 真机疑似）
            if (it.isNotEmpty()) homes = it
            // 查询为空时每个事件都会重查，日志只记一次（审查：否则刷屏）
            if (it.isNotEmpty() || !emptyLogged) Logger.i("event=home_packages count=${it.size} list=$it")
            if (it.isEmpty()) emptyLogged = true
        }
        return pkg in set
    }

    fun hasLauncherEntry(context: Context, pkg: String): Boolean = launcherCache.getOrPut(pkg) {
        runCatching { context.packageManager.getLaunchIntentForPackage(pkg) != null }.getOrDefault(true) // 查询失败按普通应用处理
    }
}
