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

    private val lock = Any()
    @Volatile private var learner: SceneLearner? = null

    fun init(context: Context) {
        synchronized(lock) { load(context) }
        publish()
    }

    /**
     * 无障碍断开时调用。只统计"被移出启用列表"的断开（排除崩溃/自家重绑/用户关闭以外的场景由列表判定）；
     * 前台未知、桌面、小狐自身不记录（解锁瞬间、回桌面不是触发场景）。
     */
    fun onDisconnected(context: Context, foreground: String?) {
        if (foreground.isNullOrBlank() || foreground == context.packageName) return
        if (A11yFixer.isRebindInProgress()) return
        if (ProtectedScenes.isProtected(foreground)) return // 已在清单内，无需再学
        if (PackageTraits.isHome(context, foreground)) return
        val target = ComponentName(context, SkipAccessibilityService::class.java).flattenToString()
        val removed = runCatching {
            target !in SecureSettingsList.read(context, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrDefault(false)
        if (!removed) return
        val newlyLearned = synchronized(lock) {
            val l = load(context)
            val hit = l.record(foreground, System.currentTimeMillis())
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, l.serialize()).apply()
            hit
        }
        publish()
        if (newlyLearned) Logger.i("event=scene_learned pkg=$foreground")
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
