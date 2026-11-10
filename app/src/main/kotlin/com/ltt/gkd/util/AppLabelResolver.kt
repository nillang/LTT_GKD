package com.ltt.gkd.util

import android.content.pm.PackageManager
import java.util.concurrent.ConcurrentHashMap

/**
 * 应用显示名解析器（§5.51 提取，广告跳过与通知过滤共用）。
 *
 * 包名 → 应用显示名，带线程安全缓存：PackageManager 查询昂贵（跳过/拦截成功才查），
 * 缓存优先、查询失败回退包名。消除 WindowEventProcessor 与 FoxNotificationListener 的重复实现。
 */
object AppLabelResolver {  // 应用显示名解析器（单例对象）

    /** 缓存上限：超过后按迭代顺序淘汰最旧项，防止长期运行缓存无限增长。 */
    private const val MAX_CACHE = 200

    /**
     * 解析包名对应的应用显示名。
     *
     * @param pm PackageManager 实例
     * @param pkg 目标包名
     * @param cache 调用方持有的缓存表（按包名线程安全）
     * @return 应用显示名；查询失败回退包名
     */
    fun resolve(pm: PackageManager, pkg: String, cache: ConcurrentHashMap<String, String>): String =
        cache.getOrPut(pkg) {
            runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg)
        }.also {
            trim(cache)
        }

    /** 有界淘汰：ConcurrentHashMap 的迭代器 remove 是安全的。 */
    private fun trim(cache: ConcurrentHashMap<String, String>) {
        if (cache.size <= MAX_CACHE) return
        val iterator = cache.keys.iterator()
        while (cache.size > MAX_CACHE && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }
}
