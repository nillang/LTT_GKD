package com.ltt.gkd.ui.settings

import com.ltt.gkd.data.prefs.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * 设置页状态与动作（R-M10）。
 *
 * Compose 只负责渲染 [ocrEnabled] 等 Flow 与回调本类方法；读写 DataStore、参数校验
 * 都在这里完成，便于单测且避免把业务逻辑散落在可组合函数里。
 *
 * @param settings 设置存储（构造注入，测试可传 mock）
 * @param scope 协程作用域（页面/测试注入；默认 Main.immediate）
 */
class SettingsViewModel(
    private val settings: SettingsStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {

    /** OCR 兜底开关。 */
    val ocrEnabled: Flow<Boolean> = settings.ocrEnabled

    /** 订阅自动更新开关。 */
    val subscriptionEnabled: Flow<Boolean> = settings.subscriptionEnabled

    /** 跳过通知开关。 */
    val skipNotificationEnabled: Flow<Boolean> = settings.skipNotificationEnabled

    /** 通知管理总开关。 */
    val notificationEnabled: Flow<Boolean> = settings.notificationEnabled

    /** 详细日志开关。 */
    val logEnabled: Flow<Boolean> = settings.logEnabled

    /** 1px 悬浮窗保活开关（默认关）。 */
    val keepAliveOverlayEnabled: Flow<Boolean> = settings.keepAliveOverlayEnabled

    /** 设备 ID。 */
    val deviceId: Flow<String> = settings.deviceId

    /** 订阅更新间隔（小时）。 */
    val subscriptionIntervalHours: Flow<Int> = settings.subscriptionIntervalHours

    /** GitHub Token。 */
    val githubToken: Flow<String> = settings.githubToken

    /** Gist ID。 */
    val gistId: Flow<String> = settings.gistId

    /** 订阅 URL。 */
    val subscriptionUrl: Flow<String> = settings.subscriptionUrl

    fun setOcrEnabled(enabled: Boolean) {
        scope.launch { settings.setOcr(enabled) }
    }

    fun setSubscriptionEnabled(enabled: Boolean) {
        scope.launch { settings.setSubscription(enabled) }
    }

    fun setSkipNotificationEnabled(enabled: Boolean) {
        scope.launch { settings.setSkipNotification(enabled) }
    }

    fun setNotificationManagerEnabled(enabled: Boolean) {
        scope.launch { settings.setNotificationEnabled(enabled) }
    }

    fun setLogEnabled(enabled: Boolean) {
        scope.launch { settings.setLog(enabled) }
    }

    fun setKeepAliveOverlayEnabled(enabled: Boolean) {
        scope.launch { settings.setKeepAliveOverlay(enabled) }
    }

    fun saveSubscriptionUrl(raw: String) {
        scope.launch { settings.setSubscriptionUrl(raw.trim()) }
    }

    /**
     * 校验并保存订阅间隔。
     *
     * @param raw 用户输入文本
     * @return 是否通过校验并已提交保存（非数字/越界返回 false，由 UI 提示）
     */
    fun saveSubscriptionInterval(raw: String): Boolean {
        val hours = raw.trim().toIntOrNull() ?: return false
        if (hours !in HOURS_RANGE) return false
        scope.launch { settings.setSubscriptionInterval(hours) }
        return true
    }

    fun saveGithubToken(raw: String) {
        scope.launch { settings.setGithubToken(raw.trim()) }
    }

    fun saveGistId(raw: String) {
        scope.launch { settings.setGistId(raw.trim()) }
    }

    companion object {
        /** 订阅间隔允许范围（小时）。 */
        val HOURS_RANGE = 1..168
    }

    /** 页面销毁时释放自建作用域，避免协程持有页面引用泄漏。 */
    fun close() {
        scope.cancel()
    }
}
