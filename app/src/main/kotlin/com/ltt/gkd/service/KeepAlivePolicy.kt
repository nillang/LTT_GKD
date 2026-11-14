package com.ltt.gkd.service

/**
 * 保活进程的纯策略（R-M14）。
 *
 * 把"何时继续保活、何时退场、何时允许自修复、悬浮窗是否启用"从 [KeepAliveService]
 * 的 Android 生命周期代码中抽离，便于 JVM 单测覆盖全部分支。
 */
object KeepAlivePolicy {

    /** 连续多少轮双健康后允许退场（30s 一轮，约 60s 防抖）。 */
    const val CONFIRM_COUNT = 2

    /**
     * 通知监听是否健康。
     *
     * 未授予通知使用权时不算"不健康"（功能未启用，不应阻止保活退场）；
     * 已授权则必须实例在连。
     */
    fun listenerHealthy(listenerGranted: Boolean, listenerConnected: Boolean): Boolean =
        !listenerGranted || listenerConnected

    /** 无障碍 + 通知监听是否都健康（双健康是唯一允许退场的条件）。 */
    fun bothHealthy(
        a11yConnected: Boolean,
        listenerGranted: Boolean,
        listenerConnected: Boolean
    ): Boolean = a11yConnected && listenerHealthy(listenerGranted, listenerConnected)

    /** 连续确认计数是否达到退场阈值。 */
    fun shouldExit(confirmCount: Int): Boolean = confirmCount >= CONFIRM_COUNT

    /**
     * 是否允许尝试无障碍自修复（fixA11y）。
     *
     * 条件：无障碍未连接 + 特权通道可用 + 距上次尝试已过节流窗口。
     */
    fun shouldAttemptA11yFix(
        a11yConnected: Boolean,
        privilegedAvailable: Boolean,
        now: Long,
        lastFixAt: Long,
        minIntervalMs: Long
    ): Boolean = !a11yConnected && privilegedAvailable && (now - lastFixAt) >= minIntervalMs

    /**
     * 是否挂载 1px 悬浮窗。
     *
     * 决策 8/R-M14：默认关闭，只有用户在设置页显式开启才挂载。
     * 无障碍侧（无需权限）与前台服务侧（需悬浮窗权限）共用该开关。
     */
    fun overlayEnabled(userEnabled: Boolean): Boolean = userEnabled
}
