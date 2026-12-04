package com.ltt.gkd.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ltt.gkd.util.TokenCipher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 全局 DataStore 委托（文件级别，整个应用共享一个实例）。
 * 必须定义在顶层，不能放在类内部——否则每次实例化 SettingsStore
 * 都会创建新的 dataStore 属性，导致 "multiple DataStores active for the same file" 崩溃。
 */
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")  // 顶层 DataStore 委托，名为 "settings"

/**
 * 全局设置存储（DataStore）。
 *
 * 注意：因为 [Logger] 在 [App.onCreate] 早期就要读 logEnabled，
 * 这里没有依赖注入；直接构造即可。
 */
class SettingsStore(private val context: Context) {  // 设置存储类

    /** 详细日志开关：控制 Logger V/D 级输出（I/W/E 始终输出）。 */
    val logEnabled: Flow<Boolean> = context.dataStore.data.map { it[KEY_LOG] ?: false }  // 详细日志 Flow，默认 false（日常只留 I/W/E，降低日志量与耗电；排查时设置页开启）
    /** OCR 兜底开关：控件树找不到时截图识别。 */
    val ocrEnabled: Flow<Boolean> = context.dataStore.data.map { it[KEY_OCR] ?: true }  // OCR 开关 Flow，默认 true
    /** 自动订阅更新开关。 */
    val subscriptionEnabled: Flow<Boolean> = context.dataStore.data.map { it[KEY_SUB] ?: false }  // 订阅开关 Flow，默认 false
    /** 订阅 URL（Gist ID）。 */
    val subscriptionUrl: Flow<String> = context.dataStore.data.map { it[KEY_SUB_URL] ?: "" }  // 订阅 URL Flow，默认空
    /** 自动更新间隔（小时），默认 24h。 */
    val subscriptionIntervalHours: Flow<Int> = context.dataStore.data.map { it[KEY_SUB_INTERVAL] ?: 24 }  // 更新间隔 Flow，默认 24 小时
    /** 跳过成功后是否发送通知。 */
    val skipNotificationEnabled: Flow<Boolean> = context.dataStore.data.map { it[KEY_NOTI_SKIP] ?: false }  // 跳过通知开关 Flow，默认 false
    /** 通知管理总开关（§10.3）：关闭后监听服务不再执行任何过滤动作。 */
    val notificationEnabled: Flow<Boolean> = context.dataStore.data.map { it[KEY_NOTI_MGR] ?: false }  // 通知管理总开关 Flow，默认 false（用户显式开启）
    suspend fun setNotificationEnabled(enabled: Boolean) = context.dataStore.edit { it[KEY_NOTI_MGR] = enabled }  // 设置通知管理总开关方法

    /** 1px 悬浮窗保活通道（R-M14）：默认关闭，用户在设置页显式开启后才挂载。 */
    val keepAliveOverlayEnabled: Flow<Boolean> = context.dataStore.data.map { it[KEY_KEEPALIVE_OVERLAY] ?: false }  // 悬浮窗保活开关，默认 false
    suspend fun setKeepAliveOverlay(enabled: Boolean) = context.dataStore.edit { it[KEY_KEEPALIVE_OVERLAY] = enabled }  // 设置悬浮窗保活开关
    /**
     * 常驻保活开关（§5.63 起默认开启）：KeepAliveService 双健康也不退场，
     * 前台服务成为常态进程锚点（GKD 同款），降低被清理器/主题引擎击杀概率。
     * 用户可在设置页显式关闭，关闭后恢复"仅掉绑空窗期临时驻留"。
     */
    val keepAliveAlways: Flow<Boolean> = context.dataStore.data.map { it[KEY_KEEPALIVE_ALWAYS] ?: true }  // 常驻保活开关 Flow，默认 true
    suspend fun setKeepAliveAlways(enabled: Boolean) = context.dataStore.edit { it[KEY_KEEPALIVE_ALWAYS] = enabled }  // 设置常驻保活开关
    /**
     * S4：无无障碍兜底通道开关（UiAutomation + Shizuku），默认关闭。
     *
     * 开启后仅在无障碍服务未连接时接管，a11y 恢复立即交还；不影响主链路默认行为。
     */
    val automationFallbackEnabled: Flow<Boolean> = context.dataStore.data.map { it[KEY_AUTOMATION_FALLBACK] ?: false }  // 兜底通道开关 Flow，默认 false
    suspend fun setAutomationFallback(enabled: Boolean) = context.dataStore.edit { it[KEY_AUTOMATION_FALLBACK] = enabled }  // 设置兜底通道开关
    /** 新版跳过引擎（方案-跳过引擎重构，默认开启；关闭即回到旧引擎，下次服务重连生效）。 */
    val newSkipEngine: Flow<Boolean> = context.dataStore.data.map { it[KEY_NEW_SKIP_ENGINE] ?: true }
    suspend fun setNewSkipEngine(enabled: Boolean) = context.dataStore.edit { it[KEY_NEW_SKIP_ENGINE] = enabled }  // 设置新版跳过引擎开关
    val sceneSwitchRecovery: Flow<Boolean> = context.dataStore.data.map { it[KEY_SCENE_SWITCH_RECOVERY] ?: true }  // 新版掉线恢复开关 Flow，默认开
    suspend fun setSceneSwitchRecovery(enabled: Boolean) = context.dataStore.edit { it[KEY_SCENE_SWITCH_RECOVERY] = enabled }  // 设置新版掉线恢复开关
    /** 当前拦截模式 ID（§10.5 N2-a）：smart / standard / strict；默认智能模式（§5.46 观察模式移除）。 */
    val notificationMode: Flow<String> = context.dataStore.data.map { prefs ->  // 当前模式 Flow
        val stored = prefs[KEY_NOTI_MODE]  // 读存量值
        if (stored.isNullOrEmpty() || stored == "observe") "smart" else stored  // 空值或已移除的观察模式 → 迁移智能（§5.46）
    }
    suspend fun setNotificationMode(modeId: String) = context.dataStore.edit { it[KEY_NOTI_MODE] = modeId }  // 设置当前模式方法
    /** 累计跳过总次数（仅增不减，除非用户手动重置）。 */
    val totalSkipCount: Flow<Int> = context.dataStore.data.map { it[KEY_TOTAL_SKIP] ?: 0 }  // 累计跳过次数 Flow，默认 0

    /** 官方规则源是否已播种（首次启动自动添加一次，用户删除后不再自动加回）。 */
    val officialSourceSeeded: Flow<Boolean> = context.dataStore.data.map { it[KEY_OFFICIAL_SEEDED] ?: false }  // 官方源播种标记 Flow，默认 false

    /** 用户手动禁用的规则 ID 集合（适用于所有来源；未在集合内视为启用）。 */
    val disabledRuleIds: Flow<Set<String>> =  // 禁用规则 ID 集合 Flow
        context.dataStore.data.map { it[KEY_DISABLED_RULES] ?: emptySet() }  // 取集合，缺失则空集合

    /** 切换某条规则的启用状态。 */
    suspend fun setRuleEnabled(ruleId: String, enabled: Boolean) = context.dataStore.edit { prefs ->  // 切换规则启用状态方法
        val set = prefs[KEY_DISABLED_RULES]?.toMutableSet() ?: mutableSetOf()  // 取禁用集合或新建
        if (enabled) set.remove(ruleId) else set.add(ruleId)  // 启用则从禁用集合移除，禁用则加入
        prefs[KEY_DISABLED_RULES] = set  // 写回
    }

    /**
     * 批量切换多条规则的启用状态（用于"整个合集"一键启用/禁用）。
     *
     * 在一次 DataStore 编辑内完成全部增删，避免逐条写入触发多次磁盘 IO 与 Flow 抖动。
     *
     * @param ruleIds 目标规则 ID 集合；为空时直接返回不做任何写入。
     * @param enabled true=全部启用（从禁用集合移除），false=全部禁用（加入禁用集合）。
     */
    suspend fun setRulesEnabled(ruleIds: Collection<String>, enabled: Boolean) {  // 批量切换规则启用状态方法
        if (ruleIds.isEmpty()) return  // 空集合直接返回
        context.dataStore.edit { prefs ->  // 单次编辑完成批量增删
            val set = prefs[KEY_DISABLED_RULES]?.toMutableSet() ?: mutableSetOf()  // 取禁用集合或新建
            if (enabled) set.removeAll(ruleIds) else set.addAll(ruleIds)  // 启用则批量移除，禁用则批量加入
            prefs[KEY_DISABLED_RULES] = set  // 写回
        }
    }

    /** 设备 ID（作者标识，上传规则时追溯）。 */
    val deviceId: Flow<String> = context.dataStore.data.map { it[KEY_DEVICE_ID] ?: "" }  // 设备 ID Flow，默认空
    suspend fun setDeviceId(id: String) = context.dataStore.edit { it[KEY_DEVICE_ID] = id }  // 设置设备 ID 方法

    /** 是否已经弹过系统通知权限请求（只在首次启动弹一次，避免每次启动骚扰）。 */
    val notifPermissionAsked: Flow<Boolean> = context.dataStore.data.map { it[KEY_NOTIF_ASKED] ?: false }  // 通知权限弹窗标记
    suspend fun setNotifPermissionAsked(v: Boolean) = context.dataStore.edit { it[KEY_NOTIF_ASKED] = v }  // 记录已请求过

    // ---- GitHub 上传相关（Token 经 TokenCipher AES-GCM 加密存储） ----
    /** GitHub Personal Access Token（读取时自动解密）。 */
    val githubToken: Flow<String> = context.dataStore.data.map {  // GitHub Token Flow
        TokenCipher.decrypt(it[KEY_GH_TOKEN] ?: "")  // 读取时 AES-GCM 解密
    }
    /** Gist ID（首次上传后自动生成并保存）。 */
    val gistId: Flow<String> = context.dataStore.data.map { it[KEY_GIST_ID] ?: "" }  // Gist ID Flow，默认空
    suspend fun setGithubToken(t: String) = context.dataStore.edit {  // 设置 GitHub Token 方法
        if (t.isEmpty()) {  // 清空 Token
            it[KEY_GH_TOKEN] = ""  // 直接写空串（无需加密）
            return@edit  // 结束
        }
        val encrypted = TokenCipher.encrypt(t)  // 写入时 AES-GCM 加密（R-M8 fail-closed）
        if (encrypted == null) {  // 加密不可用
            com.ltt.gkd.util.Logger.w("Keystore 不可用，拒绝以明文保存 GitHub Token")  // 记录原因
            return@edit  // 不落盘明文，保留旧值
        }
        it[KEY_GH_TOKEN] = encrypted  // 写入密文
    }
    suspend fun setGistId(id: String) = context.dataStore.edit { it[KEY_GIST_ID] = id }  // 设置 Gist ID 方法

    // ---- 设置项写入 ----
    suspend fun setLog(enabled: Boolean) = context.dataStore.edit { it[KEY_LOG] = enabled }  // 设置日志开关
    suspend fun setOcr(enabled: Boolean) = context.dataStore.edit { it[KEY_OCR] = enabled }  // 设置 OCR 开关
    suspend fun setSubscription(enabled: Boolean) = context.dataStore.edit { it[KEY_SUB] = enabled }  // 设置订阅开关
    suspend fun setSubscriptionUrl(url: String) = context.dataStore.edit { it[KEY_SUB_URL] = url }  // 设置订阅 URL
    suspend fun setSubscriptionInterval(hours: Int) = context.dataStore.edit { it[KEY_SUB_INTERVAL] = hours }  // 设置更新间隔
    suspend fun setSkipNotification(enabled: Boolean) = context.dataStore.edit { it[KEY_NOTI_SKIP] = enabled }  // 设置跳过通知开关
    /** 跳过成功 +1（由 WindowEventProcessor 调用）。 */
    suspend fun incrementTotalSkip() = context.dataStore.edit {  // 跳过计数 +1 方法
        it[KEY_TOTAL_SKIP] = (it[KEY_TOTAL_SKIP] ?: 0) + 1  // 累加 1
    }
    /** 重置累计跳过计数为 0（用户手动触发）。 */
    suspend fun resetTotalSkip() = context.dataStore.edit { it[KEY_TOTAL_SKIP] = 0 }  // 重置跳过计数方法
    /** 标记官方规则源已播种（首次启动自动添加官方源后置 true）。 */
    suspend fun setOfficialSourceSeeded(v: Boolean) = context.dataStore.edit { it[KEY_OFFICIAL_SEEDED] = v }  // 设置官方源播种标记

    /** 是否已展示过保活体检引导（首次启动自动进入一次，之后不再打扰）。 */
    val keepAliveGuideDone: Flow<Boolean> = context.dataStore.data.map { it[KEY_GUIDE_DONE] ?: false }  // 体检引导标记
    suspend fun setKeepAliveGuideDone(v: Boolean) = context.dataStore.edit { it[KEY_GUIDE_DONE] = v }  // 记录已展示

    /**
     * 保活体检的"手动确认"项（2026-11-19）。
     *
     * 自启动、厂商耗电管理、最近任务锁都没有公开查询接口，无法真实检测；
     * 由用户点"我已设置"确认并持久化，避免每次进页面都显示未完成（假阴性）。
     * 键值：battery / autostart / recents。
     */
    val keepAliveManualConfirmed: Flow<Set<String>> =
        context.dataStore.data.map { it[KEY_GUIDE_MANUAL] ?: emptySet() }
    suspend fun setKeepAliveManualConfirmed(key: String, confirmed: Boolean) = context.dataStore.edit {
        val current = it[KEY_GUIDE_MANUAL] ?: emptySet()
        it[KEY_GUIDE_MANUAL] = if (confirmed) current + key else current - key
    }

    companion object {  // 静态键定义
        private val KEY_LOG = booleanPreferencesKey("log_enabled")  // 日志开关键
        private val KEY_OCR = booleanPreferencesKey("ocr_enabled")  // OCR 开关键
        private val KEY_SUB = booleanPreferencesKey("subscription_enabled")  // 订阅开关键
        private val KEY_SUB_URL = stringPreferencesKey("subscription_url")  // 订阅 URL 键
        private val KEY_SUB_INTERVAL = intPreferencesKey("subscription_interval_hours")  // 更新间隔键
        private val KEY_NOTI_SKIP = booleanPreferencesKey("skip_notification_enabled")  // 跳过通知开关键
        private val KEY_NOTI_MGR = booleanPreferencesKey("notification_manager_enabled")  // 通知管理总开关键（§10.3）
        private val KEY_KEEPALIVE_OVERLAY = booleanPreferencesKey("keepalive_overlay_enabled")  // 1px 悬浮窗保活开关键（R-M14，默认关）
        private val KEY_KEEPALIVE_ALWAYS = booleanPreferencesKey("keepalive_always")  // 常驻保活开关键（§5.59 P2，默认关）
        private val KEY_NEW_SKIP_ENGINE = booleanPreferencesKey("new_skip_engine")  // 新版跳过引擎开关键
        private val KEY_SCENE_SWITCH_RECOVERY = booleanPreferencesKey("scene_switch_recovery")  // 新版掉线恢复开关键
        private val KEY_AUTOMATION_FALLBACK = booleanPreferencesKey("automation_fallback_enabled")  // S4 无无障碍兜底开关键（默认关）
        private val KEY_NOTI_MODE = stringPreferencesKey("notification_mode")  // 当前拦截模式键（§10.5 N2-a）
        private val KEY_TOTAL_SKIP = intPreferencesKey("total_skip_count")  // 累计跳过次数键
        private val KEY_OFFICIAL_SEEDED = booleanPreferencesKey("official_source_seeded")  // 官方源播种标记键
        private val KEY_DISABLED_RULES = stringSetPreferencesKey("disabled_rule_ids")  // 禁用规则 ID 集合键
        private val KEY_DEVICE_ID = stringPreferencesKey("device_id")  // 设备 ID 键
        private val KEY_GH_TOKEN = stringPreferencesKey("github_token")  // GitHub Token 键（加密存储）
        private val KEY_GIST_ID = stringPreferencesKey("gist_id")  // Gist ID 键
        private val KEY_NOTIF_ASKED = booleanPreferencesKey("notif_permission_asked")  // 通知权限首次请求标记键
        private val KEY_GUIDE_DONE = booleanPreferencesKey("keepalive_guide_done")  // 保活体检引导已展示标记键
        private val KEY_GUIDE_MANUAL = stringSetPreferencesKey("keepalive_guide_manual")  // 保活体检手动确认项集合键
    }
}
