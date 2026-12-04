package com.ltt.gkd.service

/**
 * 新版掉线恢复开关的进程级快照（由 App 订阅设置写入，即时生效）。
 *
 * 开：前台换到非敏感应用即写回，并清零退避（2026-12-04）；关：只在离开静态敏感清单时写回（旧逻辑）。
 */
object RecoveryFlags {
    @Volatile
    var sceneSwitch: Boolean = true
}
