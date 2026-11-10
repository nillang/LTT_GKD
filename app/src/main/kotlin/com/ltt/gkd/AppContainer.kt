package com.ltt.gkd

import android.content.Context
import com.ltt.gkd.data.app.WhitelistStore
import com.ltt.gkd.data.history.SkipHistoryStore
import com.ltt.gkd.data.launch.AppLaunchStore
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.data.rule.RuleRepository
import com.ltt.gkd.data.subscription.SubscriptionStore
import com.ltt.gkd.notification.data.NotificationModeStore
import com.ltt.gkd.notification.data.NotificationRuleStore
import com.ltt.gkd.notification.data.NotificationStore

/**
 * 应用组件容器（R-M9）：集中构造并持有跨页面/服务共享的存储与仓库。
 *
 * 目的：
 * 1. 把"谁依赖谁"显式化，新代码通过构造注入取依赖，而不是在任意位置 `App.get()`；
 * 2. 数据层不再反向依赖服务层（订阅调度器已迁到 `service` 包）；
 * 3. 测试可直接 `AppContainer(context)` 构造一组隔离的存储实例。
 *
 * 说明：这些存储在进程内仍是单例语义（[App] 只创建一份容器），
 * 因此 UI、无障碍服务、后台 Worker 看到的 StateFlow 与磁盘状态一致。
 */
class AppContainer(context: Context) {  // 应用组件容器

    /** 应用上下文（已转为 applicationContext，避免持有 Activity）。 */
    private val appContext: Context = context.applicationContext  // 应用上下文

    /** 全局设置存储（DataStore 偏好）。 */
    val settings: SettingsStore = SettingsStore(appContext)  // 设置存储

    /** 应用白名单。 */
    val whitelist: WhitelistStore = WhitelistStore(appContext)  // 白名单

    /** 跳过历史（JSONL + 内存 StateFlow）。 */
    val history: SkipHistoryStore = SkipHistoryStore(appContext)  // 跳过历史

    /** 应用打开记录。 */
    val launchHistory: AppLaunchStore = AppLaunchStore(appContext)  // 打开记录

    /** 规则仓库（三源合并）。 */
    val repo: RuleRepository = RuleRepository(appContext)  // 规则仓库

    /** 订阅源存储。 */
    val subscriptions: SubscriptionStore = SubscriptionStore(appContext)  // 订阅源

    /** 通知历史存储。 */
    val notificationStore: NotificationStore = NotificationStore(appContext)  // 通知历史

    /** 通知过滤规则存储。 */
    val notificationRules: NotificationRuleStore = NotificationRuleStore(appContext)  // 通知规则

    /** 拦截模式存储。 */
    val notificationModes: NotificationModeStore = NotificationModeStore(appContext)  // 拦截模式
}
