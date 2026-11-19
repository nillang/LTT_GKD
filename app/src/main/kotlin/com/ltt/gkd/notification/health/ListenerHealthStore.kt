package com.ltt.gkd.notification.health

import android.content.Context

/** 断连原因码：落盘与日志统一使用这些字符串，便于聚合统计。 */
enum class DisconnectReason(val code: String) {
    SYSTEM_UNBIND("system_unbind"),  // 系统解绑（含用户撤销授权）
    OEM_FREEZE("oem_freeze"),  // 厂商省电/冻结导致
    TIMEOUT("timeout"),  // 重绑后等待超时仍不可用
    UNKNOWN("unknown")  // 无法判定
}

/** 健康状态快照；所有时间均为 epoch millis，0 表示从未发生。 */
data class ListenerHealthSnapshot(
    val lastConnectedAt: Long,
    val lastDisconnectedAt: Long,
    val disconnectCount: Int,
    val lastReason: String,
    val rebindAttempts: Int,
    val nextRebindAt: Long,
    val lastProbeOkAt: Long,
    val lastDeliveryAt: Long,
    val lastCheckAt: Long,
    val lastAlertAt: Long,
    val lastRebindResult: String,
    /**
     * 本轮退避计数的起算时间；0 表示本轮尚未发起过重绑。
     *
     * 独立于 [lastDisconnectedAt]：重启后监听若从未绑定成功，系统不会回调
     * onListenerDisconnected，断连时间可能是 0 或陈旧值，不能作为衰减判据。
     */
    val attemptsWindowStartAt: Long = 0L,
    /**
     * 连续"系统已启用但实例不存在"的检查次数。
     *
     * vivo 实测：`FORCE STOP` 后系统 enabled 列表仍含本包，但 Live listeners 不含，
     * requestRebind 永远失败。该计数跨检查累积到阈值即判定 FORCE_STOPPED_SUSPECT，
     * 只有用户真正打开应用（清除 stopped 态）才能恢复。
     */
    val unboundStreak: Int = 0
)

/**
 * 监听健康状态持久化。
 *
 * 为什么不用内存变量：进程被系统杀掉后内存状态全部丢失，看门狗重启后无法区分
 * “从来没连过”和“刚断开还没重连”。SharedPreferences 写入量级很低（心跳最多每分钟一次），
 * 且系统保证同一进程内同名文件只有一个实例，服务/Worker/UI 读写天然一致。
 */
class ListenerHealthStore private constructor(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun snapshot(): ListenerHealthSnapshot = synchronized(LOCK) {
        ListenerHealthSnapshot(
            lastConnectedAt = prefs.getLong(KEY_LAST_CONNECTED, 0L),
            lastDisconnectedAt = prefs.getLong(KEY_LAST_DISCONNECTED, 0L),
            disconnectCount = prefs.getInt(KEY_DISCONNECT_COUNT, 0),
            lastReason = prefs.getString(KEY_LAST_REASON, "") ?: "",
            rebindAttempts = prefs.getInt(KEY_REBIND_ATTEMPTS, 0),
            nextRebindAt = prefs.getLong(KEY_NEXT_REBIND, 0L),
            lastProbeOkAt = prefs.getLong(KEY_LAST_PROBE_OK, 0L),
            lastDeliveryAt = prefs.getLong(KEY_LAST_DELIVERY, 0L),
            lastCheckAt = prefs.getLong(KEY_LAST_CHECK, 0L),
            lastAlertAt = prefs.getLong(KEY_LAST_ALERT, 0L),
            lastRebindResult = prefs.getString(KEY_LAST_REBIND_RESULT, "") ?: "",
            attemptsWindowStartAt = prefs.getLong(KEY_ATTEMPTS_WINDOW_START, 0L),
            unboundStreak = prefs.getInt(KEY_UNBOUND_STREAK, 0)
        )
    }

    /** 系统绑定成功：退避序列与计数锚点必须成对复位，否则下一轮掉线不会重新快速抢占。 */
    fun recordConnected(now: Long) {
        synchronized(LOCK) {
            prefs.edit()
                .putLong(KEY_LAST_CONNECTED, now)
                .putInt(KEY_REBIND_ATTEMPTS, 0)
                .putLong(KEY_NEXT_REBIND, 0L)
                .putLong(KEY_ATTEMPTS_WINDOW_START, 0L)
                .putString(KEY_LAST_REBIND_RESULT, "connected")
                .putInt(KEY_UNBOUND_STREAK, 0)
                .apply()
        }
    }

    /** 读旧值再自增，必须与其它读改写操作共用同一把锁（实例由 [of] 每次新建，不能用实例锁）。 */
    fun recordDisconnected(now: Long, reason: DisconnectReason) {
        synchronized(LOCK) {
            prefs.edit()
                .putLong(KEY_LAST_DISCONNECTED, now)
                .putInt(KEY_DISCONNECT_COUNT, prefs.getInt(KEY_DISCONNECT_COUNT, 0) + 1)
                .putString(KEY_LAST_REASON, reason.code)
                .apply()
        }
    }

    fun recordProbeOk(now: Long) {
        prefs.edit().putLong(KEY_LAST_PROBE_OK, now).apply()
    }

    /** 心跳节流由调用方控制，避免每条通知都触发磁盘写入。 */
    fun recordDelivery(now: Long) {
        prefs.edit().putLong(KEY_LAST_DELIVERY, now).apply()
    }

    fun recordCheck(now: Long) {
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
    }

    /**
     * 读旧计数再自增，与 [snapshot] 共用锁保证退避次数不丢。
     *
     * 锚点为 0 时以本次时间为起算点；已起算则保留原值（衰减窗口必须覆盖整轮序列）。
     */
    fun recordRebindAttempt(now: Long, nextAt: Long, result: String) {
        synchronized(LOCK) {
            val editor = prefs.edit()
                .putInt(KEY_REBIND_ATTEMPTS, prefs.getInt(KEY_REBIND_ATTEMPTS, 0) + 1)
                .putLong(KEY_NEXT_REBIND, nextAt)
                .putString(KEY_LAST_REBIND_RESULT, result)
            if (prefs.getLong(KEY_ATTEMPTS_WINDOW_START, 0L) == 0L) {
                editor.putLong(KEY_ATTEMPTS_WINDOW_START, now)
            }
            editor.apply()
        }
    }

    /**
     * 退避计数与锚点成对复位（系统绑定成功、探针恢复健康、或计数超衰减窗口时调用）。
     *
     * 两者必须一起清：只清计数会让下一次 [recordRebindAttempt] 沿用旧锚点，
     * 于是衰减窗口立刻再次满足，退避序列永远停在第一次的 30 秒，快速抢占能力名存实亡。
     */
    fun clearBackoff() {
        synchronized(LOCK) {
            prefs.edit()
                .putInt(KEY_REBIND_ATTEMPTS, 0)
                .putLong(KEY_NEXT_REBIND, 0L)
                .putLong(KEY_ATTEMPTS_WINDOW_START, 0L)
                .apply()
        }
    }

    fun recordAlert(now: Long) {
        prefs.edit().putLong(KEY_LAST_ALERT, now).apply()
    }

    /**
     * 记录一次"系统已启用但实例不存在"的检查，返回累计连续次数。
     *
     * 用累加而不是单纯时间窗判断：FORCE STOP 后 enabled 一直为 true，
     * 但系统不会回调断连，只能靠反复检查的连续性区分"瞬态绑定竞态"与"真被冻结"。
     */
    fun recordUnbound(): Int {
        synchronized(LOCK) {
            val next = prefs.getInt(KEY_UNBOUND_STREAK, 0) + 1
            prefs.edit().putInt(KEY_UNBOUND_STREAK, next).apply()
            return next
        }
    }

    /** 监听已绑定或用户已撤销授权时清除连续未绑定计数。 */
    fun clearUnbound() {
        synchronized(LOCK) {
            if (prefs.getInt(KEY_UNBOUND_STREAK, 0) != 0) {
                prefs.edit().putInt(KEY_UNBOUND_STREAK, 0).apply()
            }
        }
    }

    companion object {
        /** 进程级单锁：所有状态实例共享，保护跨实例的读改写（实例由 [of] 按需新建）。 */
        private val LOCK = Any()

        private const val PREFS_NAME = "listener_health"
        private const val KEY_LAST_CONNECTED = "last_connected_at"
        private const val KEY_LAST_DISCONNECTED = "last_disconnected_at"
        private const val KEY_DISCONNECT_COUNT = "disconnect_count"
        private const val KEY_LAST_REASON = "last_reason"
        private const val KEY_REBIND_ATTEMPTS = "rebind_attempts"
        private const val KEY_NEXT_REBIND = "next_rebind_at"
        private const val KEY_LAST_PROBE_OK = "last_probe_ok_at"
        private const val KEY_LAST_DELIVERY = "last_delivery_at"
        private const val KEY_LAST_CHECK = "last_check_at"
        private const val KEY_LAST_ALERT = "last_alert_at"
        private const val KEY_LAST_REBIND_RESULT = "last_rebind_result"
        private const val KEY_ATTEMPTS_WINDOW_START = "attempts_window_start_at"
        private const val KEY_UNBOUND_STREAK = "unbound_streak"

        fun of(context: Context): ListenerHealthStore = ListenerHealthStore(context)
    }
}
