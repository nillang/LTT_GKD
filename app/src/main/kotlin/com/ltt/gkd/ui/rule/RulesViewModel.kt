package com.ltt.gkd.ui.rule

import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleGroup
import com.ltt.gkd.data.rule.RuleRepository
import com.ltt.gkd.data.rule.RuleSource
import com.ltt.gkd.data.subscription.SubscriptionSource
import com.ltt.gkd.data.subscription.SubscriptionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 规则页状态与动作（R-M10）。
 *
 * 三 Tab 的数据流、开关写入、删除与刷新都从这里发起；Compose 只订阅 StateFlow 并渲染。
 * 构造注入仓库/设置/订阅存储，便于单测而不依赖 Android 界面。
 *
 * @param repo 规则仓库
 * @param settings 设置存储（启用/禁用集合）
 * @param subscriptions 订阅源存储（多源管理）
 * @param scope 动作协程作用域
 */
class RulesViewModel(
    private val repo: RuleRepository,
    private val settings: SettingsStore,
    private val subscriptions: SubscriptionStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {

    /** 本地规则。 */
    val localRules: StateFlow<List<Rule>> = repo.localRules

    /** 订阅规则（已安装 + 通用兜底）。 */
    val subscribedRules: StateFlow<List<Rule>> = repo.subscribedRules

    /** 未安装应用的订阅规则。 */
    val subscribedInactive: StateFlow<List<Rule>> = repo.subscribedInactive

    /** 内置规则。 */
    val builtInRules: StateFlow<List<Rule>> = repo.builtInRules

    /** 内置合集分组。 */
    val builtInGroups: StateFlow<List<RuleGroup>> = repo.builtInGroups

    /** 被更高优先级来源覆盖的规则 ID → 来源。 */
    val overrides: StateFlow<Map<String, RuleSource>> = repo.overrides

    /** 已禁用的规则 ID 集合。 */
    val disabledRuleIds: StateFlow<Set<String>> =
        settings.disabledRuleIds.stateIn(scope, SharingStarted.Eagerly, emptySet())

    /** 订阅源列表。 */
    val sources: StateFlow<List<SubscriptionSource>> =
        subscriptions.sources.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** 首次进入/手动刷新：重新合并三源规则。 */
    fun reload() {
        scope.launch { repo.reload() }
    }

    /** 单条规则启用/禁用。 */
    fun setRuleEnabled(ruleId: String, enabled: Boolean) {
        scope.launch { settings.setRuleEnabled(ruleId, enabled) }
    }

    /** 合集批量启用/禁用。 */
    fun setRulesEnabled(ruleIds: Collection<String>, enabled: Boolean) {
        scope.launch { settings.setRulesEnabled(ruleIds, enabled) }
    }

    /** 订阅源启用/禁用。 */
    fun setSourceEnabled(sourceId: String, enabled: Boolean) {
        scope.launch { subscriptions.setEnabled(sourceId, enabled) }
    }

    /** 删除本地规则。 */
    fun deleteLocalRule(ruleId: String) {
        scope.launch { repo.deleteLocalRule(ruleId) }
    }

    /** 删除订阅源：先删源记录，再删该源下载的规则文件，最后重新合并。 */
    fun deleteSource(sourceId: String) {
        scope.launch {
            subscriptions.delete(sourceId) // 删除源记录
            repo.subscribedDirFile.listFiles { file -> file.name.startsWith("${sourceId}__") }
                ?.forEach { it.delete() } // 删除该源落地文件
            repo.reload() // 重新合并
        }
    }

    /** 页面销毁时释放自建作用域，避免 stateIn 收集与动作协程泄漏。 */
    fun close() {
        scope.cancel()
    }
}
