package com.ltt.gkd.util

import com.ltt.gkd.automation.AutomationNode
import com.ltt.gkd.automation.AutomationNodeJsonAdapter
import com.ltt.gkd.automation.AutomationSnapshot
import com.ltt.gkd.automation.AutomationSnapshotJsonAdapter
import com.ltt.gkd.data.history.SkipRecord
import com.ltt.gkd.data.rule.MatchAction
import com.ltt.gkd.data.rule.MatchActionJsonAdapter
import com.ltt.gkd.data.rule.MatchTarget
import com.ltt.gkd.data.rule.MatchTargetJsonAdapter
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleJsonAdapter
import com.ltt.gkd.data.rule.RuleSet
import com.ltt.gkd.data.rule.RuleSetJsonAdapter
import com.ltt.gkd.data.subscription.SubscriptionSource
import com.ltt.gkd.data.subscription.SubscriptionSourceJsonAdapter
import com.ltt.gkd.data.history.SkipRecordJsonAdapter
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonAdapter.Factory
import com.squareup.moshi.Moshi
import java.lang.reflect.Type

/**
 * 统一的 Moshi 适配器工厂。
 *
 * 背景：moshi-kotlin-codegen（KSP）在编译期为每个 [@JsonClass(generateAdapter = true)] 数据类生成
 * 独立的 JsonAdapter 类（如 [RuleSetJsonAdapter]），但不会自动注册到 Moshi 实例。
 * Android APK 运行时 Moshi 可能通过某些内部机制发现它们，但 Robolectric 单元测试环境下不可靠，
 * 导致所有 JSON 解析在测试中静默失败（runCatching 吞掉异常）。
 *
 * 本工厂集中注册所有 KSP 生成的适配器，确保在任意环境（真机 / Robolectric / JVM）下都能正确解析。
 *
 * 用法：
 * ```kotlin
 * val moshi = Moshi.Builder().add(GeneratedAdaptersFactory).build()
 * ```
 */
object GeneratedAdaptersFactory : Factory { // Moshi 适配器工厂对象，实现 Factory 接口

    override fun create( // 核心方法：根据类型返回对应的 JsonAdapter
        type: Type, // 目标类型（由 Moshi 传入）
        annotations: Set<Annotation>, // 类型上的注解（当前所有类无自定义 Moshi 注解，忽略）
        moshi: Moshi // Moshi 实例（用于内部构造依赖类型的 adapter）
    ): JsonAdapter<*>? { // 返回对应适配器，未知类型返回 null 让 Moshi 继续查找
        return when (type) { // 按类型分发
            RuleSet::class.java -> RuleSetJsonAdapter(moshi) // RuleSet 规则集适配器
            Rule::class.java -> RuleJsonAdapter(moshi) // Rule 规则适配器
            MatchTarget::class.java -> MatchTargetJsonAdapter(moshi) // MatchTarget 匹配目标适配器
            MatchAction::class.java -> MatchActionJsonAdapter(moshi) // MatchAction 匹配动作适配器
            SubscriptionSource::class.java -> SubscriptionSourceJsonAdapter(moshi) // SubscriptionSource 订阅源适配器
            SkipRecord::class.java -> SkipRecordJsonAdapter(moshi) // SkipRecord 跳过记录适配器
            AutomationSnapshot::class.java -> AutomationSnapshotJsonAdapter(moshi) // S4 窗口快照适配器
            AutomationNode::class.java -> AutomationNodeJsonAdapter(moshi) // S4 快照节点适配器
            else -> null // 未知类型返回 null
        }
    }
}
