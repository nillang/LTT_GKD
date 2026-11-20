package com.ltt.gkd.automation

import android.content.Context
import com.ltt.gkd.App
import com.ltt.gkd.service.ShizukuController
import com.ltt.gkd.service.SkipAccessibilityService
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

/**
 * S4 通道编排器：决定"何时启用/停用 UiAutomation 兜底通道"。
 *
 * 启用条件（全部满足）：
 * 1. 用户显式开启设置开关（默认关闭）；
 * 2. 无障碍服务当前未连接（[SkipAccessibilityService.instance] 为 null）；
 * 3. Shizuku 可用且已授权。
 *
 * 交还条件（任一满足）：无障碍恢复连接、开关关闭、Shizuku 掉线/未授权。
 * 两条通道严格互斥，且 automation 事件入口还会再次校验 a11y 实例（双保险）。
 */
object AutomationCoordinator {

    /** 掉绑去抖：vivo 的短抖动常被 S0 在数百毫秒内修好，避免无谓拉起特权进程。 */
    private const val A11Y_DOWN_DEBOUNCE_MS = 400L

    /** 绑定失败后的重试间隔（毫秒）。 */
    private const val RETRY_INTERVAL_MS = 10_000L

    /** 最多连续绑定尝试次数（避免 Shizuku 半死状态下无限重试）。 */
    private const val MAX_BIND_ATTEMPTS = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Shizuku binder 生命周期代数：binder 恢复/死亡时触发重新编排。 */
    private val shizukuGeneration = MutableStateFlow(0)

    private var controller: AutomationSkipController? = null
    private var job: Job? = null
    private var listenersRegistered = false

    /**
     * 启动编排（进程级调用一次，幂等）。
     *
     * @param context 应用上下文
     */
    fun start(context: Context) {
        if (job != null) return
        val app = context.applicationContext as? App ?: return
        val container = app.container
        val c = AutomationSkipController(
            app,
            container.repo,
            container.whitelist,
            container.history,
            container.launchHistory,
            container.settings
        )
        controller = c
        registerShizukuListeners()
        job = scope.launch {
            combine(
                app.settings.automationFallbackEnabled,
                SkipAccessibilityService.connected,
                shizukuGeneration
            ) { enabled, a11yConnected, gen -> Triple(enabled, a11yConnected, gen) }
                .distinctUntilChanged()
                .collectLatest { (enabled, a11yConnected, _) ->
                    if (!enabled || a11yConnected || !ShizukuController.hasPermission()) {
                        stopChannel()
                        return@collectLatest
                    }
                    delay(A11Y_DOWN_DEBOUNCE_MS) // 抖动窗口内 a11y 可能已恢复，collectLatest 会取消本次
                    var attempt = 0
                    while (currentCoroutineContext().isActive && attempt < MAX_BIND_ATTEMPTS) {
                        if (AutomationBridge.bind(app, c::onEvent)) {
                            c.activate()
                            Logger.i("event=automation_takeover reason=a11y_down")
                            return@collectLatest
                        }
                        attempt++
                        Logger.w("event=automation_bind_retry attempt=$attempt")
                        delay(RETRY_INTERVAL_MS)
                    }
                    Logger.w("event=automation_takeover_abandon attempts=$MAX_BIND_ATTEMPTS")
                }
        }
    }

    /** 停用通道并解绑特权进程。 */
    private suspend fun stopChannel() {
        controller?.deactivate()
        AutomationBridge.unbind()
    }

    /** 注册 Shizuku binder/授权监听（进程生命周期只注册一次）。 */
    private fun registerShizukuListeners() {
        if (listenersRegistered) return
        listenersRegistered = true
        runCatching {
            Shizuku.addBinderReceivedListener { shizukuGeneration.value++ }
            Shizuku.addBinderDeadListener {
                Logger.w("event=automation_shizuku_dead")
                shizukuGeneration.value++
                scope.launch { stopChannel() }
            }
            // 用户从设置页/健康页授权的回调：授权成功后重新编排（否则要等下一次 binder/开关变化）
            ShizukuController.addPermissionResultListener { _, _ -> shizukuGeneration.value++ }
        }.onFailure { Logger.d("注册 Shizuku 监听失败（S4 通道不可用）", it) }
    }
}
