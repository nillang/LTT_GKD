package com.ltt.gkd.util

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.delay

/**
 * `Settings.Secure` 中冒号分隔列表的读写（§5.64 去重）。
 *
 * [com.ltt.gkd.service.A11yFixer] 与 [com.ltt.gkd.notification.health.ListenerFixer] 都需要
 * "已含则移除→延时→加回、不含则追加"的强制重绑手法，差异只在键名与日志；
 * 抽到这里避免两处各维护一份格式解析与拼接。
 */
object SecureSettingsList {

    /** 读取列表（空串/空项自动过滤）。 */
    fun read(context: Context, key: String): List<String> =
        Settings.Secure.getString(context.contentResolver, key)
            ?.split(':')
            ?.filter { it.isNotBlank() }
            ?: emptyList()

    /** 写回列表（冒号分隔）。 */
    fun write(context: Context, key: String, items: List<String>) {
        Settings.Secure.putString(context.contentResolver, key, items.joinToString(":"))
    }

    /**
     * 已含 [target] 时移除 → 延时 → 加回（强制系统重新绑定）；不含时直接追加。
     *
     * @param delayMs 两次写入之间的等待：太短系统不消化变化，太长恢复慢
     * @return true 表示走了"移除→加回"路径（列表原本已含目标）
     */
    suspend fun removeThenAdd(
        context: Context,
        key: String,
        target: String,
        delayMs: Long
    ): Boolean {
        val current = read(context, key)
        if (target !in current) {
            write(context, key, current + target) // 路径 A：直接追加
            return false
        }
        val without = current.filter { it != target } // 路径 B：先移除
        write(context, key, without)
        delay(delayMs) // 等待系统消化移除事件
        write(context, key, without + target) // 再加回，触发重绑
        return true
    }
}
