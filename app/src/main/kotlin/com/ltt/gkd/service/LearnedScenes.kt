package com.ltt.gkd.service

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import com.ltt.gkd.util.Logger
import com.ltt.gkd.util.PackageTraits
import com.ltt.gkd.util.ProtectedScenes
import com.ltt.gkd.util.SecureSettingsList

/**
 * [SceneLearner] 的持久化与接入（2026-12-04）：启动时载入并发布到 [ProtectedScenes.learned]；
 * 无障碍断开时若本服务已被移出启用列表，记录当时的前台应用。
 */
object LearnedScenes {
    private const val PREFS = "learned_scenes"
    private const val KEY = "entries"

    /** 写回后撑过这么久没被同一应用移除即算存活（12-07 真机统计口径）。 */
    private const val SURVIVE_MS = 60_000L

    private val lock = Any()
    @Volatile private var learner: SceneLearner? = null
    /** 待判定的写回：包名与写回时间（仅内存，进程被杀则放弃这一次）。 */
    @Volatile private var pending: Pair<String, Long>? = null

    fun init(context: Context) {
        synchronized(lock) { load(context) }
        publish()
    }

    /**
     * 无障碍断开时调用。只统计"被移出启用列表"的断开（排除崩溃/自家重绑/用户关闭以外的场景由列表判定）；
     * 前台未知、桌面、小狐自身不记录（解锁瞬间、回桌面不是触发场景）。
     */
    fun onDisconnected(context: Context, foreground: String?) {
        if (A11yFixer.isRebindInProgress()) return
        val target = ComponentName(context, SkipAccessibilityService::class.java).flattenToString()
        val removed = runCatching {
            target !in SecureSettingsList.read(context, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrDefault(false)
        if (!removed) return
        resolvePending(context, System.currentTimeMillis(), removedIn = foreground)
        if (foreground.isNullOrBlank() || foreground == context.packageName) return
        if (ProtectedScenes.isProtected(foreground)) return // 已在清单内，无需再学
        if (PackageTraits.isHome(context, foreground)) return
        val newlyLearned = synchronized(lock) {
            val l = load(context)
            val hit = l.record(foreground, System.currentTimeMillis())
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, l.serialize()).apply()
            hit
        }
        publish()
        if (newlyLearned) Logger.i("event=scene_learned pkg=$foreground")
    }

    /**
     * 在"仅靠学习命中"的场景内完成一次写回（[A11yFixer] 安全阀放行后调用，2026-12-07）。
     * 结果在下一次移除或下一次写回时判定：同一应用内 [SURVIVE_MS] 内再被移除记为失败，
     * 撑过 [SURVIVE_MS] 记为存活；期间换到别的应用被移除则无法归因，丢弃。
     */
    fun onWriteBack(context: Context, pkg: String) {
        val now = System.currentTimeMillis()
        resolvePending(context, now, removedIn = null)
        synchronized(lock) { pending = pkg to now }
    }

    /** 判定上一次写回的结果；[removedIn] 为 null 表示不是因移除而判定（只能判"已存活"）。 */
    private fun resolvePending(context: Context, now: Long, removedIn: String?) {
        var log: String? = null
        val demotedPkg = synchronized(lock) {
            val (pkg, at) = pending ?: return
            val elapsed = now - at
            val survived = when {
                elapsed >= SURVIVE_MS -> true
                removedIn == null -> return // 尚未满存活期，保留待判
                removedIn == pkg -> false
                else -> null // 换了应用才被移除，无法归因
            }
            pending = null
            if (survived == null) return
            val l = load(context)
            val demoted = l.recordOutcome(pkg, survived, now)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, l.serialize()).apply()
            log = "event=scene_outcome pkg=$pkg survived=$survived elapsed=$elapsed"
            pkg.takeIf { demoted }
        }
        log?.let { Logger.i(it) }
        if (demotedPkg != null) {
            publish()
            Logger.i("event=scene_demoted pkg=$demotedPkg")
        }
    }

    private fun load(context: Context): SceneLearner =
        learner ?: SceneLearner.parse(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        ).also { learner = it }

    private fun publish() {
        val l = learner ?: return
        ProtectedScenes.learned = synchronized(lock) { l.learned(System.currentTimeMillis()) }
    }
}
