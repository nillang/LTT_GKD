package com.ltt.gkd.accessibility.scan

/**
 * 新版跳过引擎开关的进程级快照（由 App 订阅设置写入）。
 * WindowEventProcessor 构造时读取，切换后下次无障碍服务重连生效。
 */
object SkipEngineFlags {
    @Volatile
    var newEngine: Boolean = true
}
