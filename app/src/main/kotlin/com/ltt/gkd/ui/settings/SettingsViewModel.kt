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

    /** 常驻保活开关（§5.59 P2，默认关）。 */
    val keepAliveAlways: Flow<Boolean> = settings.keepAliveAlways

    /** S4 无无障碍兜底开关（UiAutomation + Shizuku，默认关）。 */
    val automationFallbackEnabled: Flow<Boolean> = settings.automationFallbackEnabled
    val newSkipEngine: Flow<Boolean> = settings.newSkipEngine

    /** 新版跳过引擎开关：下次无障碍服务重连生效。 */
    fun setNewSkipEngine(enabled: Boolean) {
        scope.launch { settings.setNewSkipEngine(enabled) }
    }

    /** 新版掉线恢复开关：即时生效。 */
    val sceneSwitchRecovery: Flow<Boolean> = settings.sceneSwitchRecovery

    fun setSceneSwitchRecovery(enabled: Boolean) {
        scope.launch { settings.setSceneSwitchRecovery(enabled) }
    }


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
        scope.launch {
            settings.setNotificationEnabled(enabled)
            // §5.59：开关切换即触发健康检查——开启立即排程闹钟（不等 15 分钟看门狗周期），
            // 关闭立即撤销告警并取消闹钟（不等 5 分钟探活周期），双向即时收敛。
            // 检查是尽力而为的副作用（内部自带兜底），失败不影响已完成的设置写入。
            runCatching {
                com.ltt.gkd.notification.health.ListenerHealthCoordinator.check(
                    com.ltt.gkd.App.get(),
                    if (enabled) "switch_on" else "switch_off" // 触发来源（日志用）
                )
            }.onFailure { com.ltt.gkd.util.Logger.d("开关切换后的健康检查触发失败（不影响设置生效）", it) } // 失败仅记 debug
        }
    }

    fun setLogEnabled(enabled: Boolean) {
        scope.launch { settings.setLog(enabled) }
    }

    fun setKeepAliveOverlayEnabled(enabled: Boolean) {
        scope.launch { settings.setKeepAliveOverlay(enabled) }
    }

    fun setKeepAliveAlways(enabled: Boolean) {
        scope.launch {
            settings.setKeepAliveAlways(enabled)
            val ctx = com.ltt.gkd.App.get() // 应用上下文
            val svc = android.content.Intent(ctx, com.ltt.gkd.service.KeepAliveService::class.java) // 保活服务意图
            if (enabled) { // §5.59 P2：开启即拉起保活服务（不等开机广播/掉绑事件），前台 UI 拉起 FGS 不受后台限制
                runCatching {
                    if (android.os.Build.VERSION.SDK_INT >= 26) { // Android 8+ 前台启动
                        ctx.startForegroundService(svc) // 前台启动
                    } else { // 低版本
                        ctx.startService(svc) // 普通启动
                    }
                }.onFailure { com.ltt.gkd.util.Logger.w("常驻保活开启后拉起服务失败，下次开机/掉绑时自动生效", it) } // 失败仅记 warn
            } else { // §5.63：关闭常驻后立即退场，恢复"仅掉绑空窗期临时驻留"
                runCatching { ctx.stopService(svc) }
                    .onFailure { com.ltt.gkd.util.Logger.d("常驻保活关闭后停止服务失败", it) }
            }
        }
    }

    /** S4：切换无无障碍兜底通道开关（由 [com.ltt.gkd.automation.AutomationCoordinator] 响应式接管）。 */
    fun setAutomationFallbackEnabled(enabled: Boolean) {
        scope.launch {
            settings.setAutomationFallback(enabled)
            // 开启时若 Shizuku 已运行但未授权，借用户点击时机拉起授权框（不允许静默弹窗）
            if (enabled && !com.ltt.gkd.service.ShizukuController.hasPermission()) {
                val requested = com.ltt.gkd.service.ShizukuController.requestPermission()
                if (!requested) {
                    com.ltt.gkd.util.Logger.d("S4 开启但 Shizuku 不可用（未安装/未运行），通道保持待命")
                }
            }
        }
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
