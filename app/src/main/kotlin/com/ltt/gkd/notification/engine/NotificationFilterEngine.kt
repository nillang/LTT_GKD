package com.ltt.gkd.notification.engine

import com.ltt.gkd.notification.data.NotificationActionType
import com.ltt.gkd.notification.data.NotificationRule

/**
 * 到达通知的抽象快照（§10.4 任务②）。
 *
 * 引擎不依赖 Android 的 Notification/StatusBarNotification 类型——
 * 系统通知对象在服务层（任务③ FoxNotificationListener）解析为本类后进入引擎，
 * 保证引擎是纯 JVM 可单测的纯函数逻辑（与 RuleMatcher 的设计动机一致）。
 */
data class IncomingNotification(  // 到达通知快照数据类
    val packageName: String,  // 来源应用包名
    val channelId: String = "",  // 渠道 ID（Android 8+；低版本或无渠道为空）
    val title: String = "",  // 通知标题
    val text: String = "",  // 通知正文
    val channelName: String = "",  // 渠道显示名（跨品牌通用信号，2026-12-04）
    val category: String = ""  // Notification.category（标准分类：promo / recommendation / msg …）
)

/**
 * 通知过滤引擎（§10.4 任务②，MVP 纯规则引擎）。
 *
 * 职责：给定规则列表与到达通知，返回首条命中的规则（按优先级降序）。
 * 与广告跳过的 RuleEngine 对齐的"包名 → 条件 → 动作"三段式语义：
 * - 包名匹配：规则 packageName 为空 = 任意应用；非空 = 精确相等
 * - 渠道匹配：规则 channelId 为空 = 任意渠道；非空 = 精确相等（渠道 ID 区分大小写）
 * - 关键词匹配：规则 keywords 为空 = 该应用/渠道全部通知命中（应用级开关的实现基础）；
 *   非空 = 标题或正文任一关键词包含命中即命中
 *
 * 设计决策（2026-10-09）：
 * - **MVP 不做动作节流**：通知场景每条通知独立判断+独立执行——若按规则节流（类似广告
 *   跳过的 throttleMs），静默动作会在窗口内漏拦后续营销通知，与"清净"目标背道而驰；
 *   NotificationRule.throttleMs 字段保留，语义留 N2 场景化定义（如 BuzzKill 式 Cooldown
 *   防连续震动打扰，作用于"提醒方式"而非"是否拦截"）。
 * - 引擎只决策"命中哪条规则"，动作执行（cancel/落库/渠道建议）由服务层负责，保持纯函数。
 */
class NotificationFilterEngine {  // 通知过滤引擎类

    // 规则列表来自 StateFlow 不可变快照，同一实例可安全复用排序结果；
    // 旧实现每条通知都重新 filter+sorted（O(n log n)），营销高峰时是纯浪费。
    @Volatile
    private var sortedSource: List<NotificationRule>? = null

    @Volatile
    private var sortedEnabled: List<NotificationRule> = emptyList()

    private fun sortedEnabledRules(rules: List<NotificationRule>): List<NotificationRule> {
        val cached = sortedSource
        if (cached == rules) return sortedEnabled // 同一快照直接复用
        val sorted = rules.filter { it.enabled }.sortedByDescending { it.priority }
        sortedSource = rules
        sortedEnabled = sorted
        return sorted
    }

    /**
     * 评估到达通知，返回首条命中的规则。
     *
     * **反向护栏（§10.5 N2-a 任务③）最高优先**：护栏判定（isProtectedByGuardrail）
     * 先于一切规则执行——验证码/支付/订单等关键通知强制放行，任何模式与规则都不可覆盖
     * （对齐 §1.3"宁可漏跳不误点"哲学：通知误杀代价远高于广告漏跳，验证码被静默是真实损失）。
     *
     * @param rules 全量规则（enabled 与否都会传入，此处过滤）
     * @param incoming 到达通知快照
     * @return 按 [NotificationRule.priority] 降序遍历的首条命中规则；无命中或命中护栏返回 null（放行）
     */
    fun evaluate(rules: List<NotificationRule>, incoming: IncomingNotification): NotificationRule? {
        if (isProtectedByGuardrail(incoming)) return null
        return sortedEnabledRules(rules).firstOrNull { matches(it, incoming) }
    }

    /**
     * 通知栏补扫（2026-12-04）：对现存通知判定，只返回会被取消（SILENCE/DISMISS）的通知。
     * 监听断开或进程冻结期间到达的通知收不到 onNotificationPosted，重连后由此补清。
     *
     * @param active 现存通知（系统 key → 快照）
     * @return 需取消的通知 key 与命中规则
     */
    fun sweep(
        rules: List<NotificationRule>,
        active: List<Pair<String, IncomingNotification>>
    ): List<Pair<String, NotificationRule>> = active.mapNotNull { (key, incoming) ->
        val hit = evaluate(rules, incoming) ?: return@mapNotNull null
        if (hit.action == NotificationActionType.SILENCE || hit.action == NotificationActionType.DISMISS) key to hit else null
    }

    companion object {  // 纯函数匹配与护栏（companion 便于单测直接调用）

        /**
         * 反向护栏关键词（§10.5 N2-a 任务③）：标题或正文**包含任一关键词**即强制放行。
         *
         * 选取原则：只收录"误杀即真实损失"的高危词——验证码/支付/订单/快递/来电；
         * 不收录低危词（避免护栏过宽反向掩护营销，如"福利/补贴"绝不进护栏）。
         */
        private val GUARDRAIL_KEYWORDS = listOf(  // 强护栏：任何渠道都放行
            "验证码",  // 短信验证码
            "动态码",  // 动态口令
            "校验码",  // 校验码
            "动态密码",  // 动态密码
            "取件码",  // 快递取件码
            "来电"  // 来电提醒
        )  // 护栏关键词列表

        /**
         * 弱护栏（2026-12-04 拆分）：营销文案也常用这些词（"话费补贴""支付享优惠"），
         * 只在非营销渠道生效；来自 [MARKETING_CHANNELS] 的通知不受其保护。
         */
        private val WEAK_GUARDRAIL_KEYWORDS = listOf(
            "支付",  // 支付结果/待支付
            "订单",  // 订单状态
            "快递",  // 快递物流
            "话费",  // 话费余额/充值（运营商关键通知）
            "账单"  // 账单出账（金融关键通知）
        )

        /**
         * vivo 推送的营销分类渠道（各应用编号统一，2026-12-04 真机 dumpsys 核实）：
         * VPushChannel_0 运营消息 / _4 精彩消息 / _6 推荐消息；_1 系统消息、_2 即时消息不在此列。
         */
        private val MARKETING_CHANNELS = setOf("VPushChannel_0", "VPushChannel_4", "VPushChannel_6")

        /** 跨品牌营销信号：渠道显示名关键词（预置规则 channelNameKeywords 同源）。 */
        private val MARKETING_CHANNEL_NAME_WORDS = listOf("运营", "营销", "推广", "促销", "广告", "推荐", "精彩")

        /** Android 标准通知分类中的营销类（Notification.CATEGORY_PROMO / CATEGORY_RECOMMENDATION）。 */
        private val MARKETING_CATEGORIES = setOf("promo", "recommendation")

        /** 通知是否来自营销来源（渠道 ID / 渠道名 / 标准分类任一）。 */
        private fun isMarketingSource(incoming: IncomingNotification): Boolean {
            val name = normalizedChannelName(incoming.channelName)
            return incoming.channelId in MARKETING_CHANNELS ||
                incoming.category in MARKETING_CATEGORIES ||
                MARKETING_CHANNEL_NAME_WORDS.any { name.contains(it) }
        }

        /** 渠道名匹配前去掉"运营商"（审查："运营商通知"含"运营"，话费/欠费提醒会被当营销静默）。 */
        private fun normalizedChannelName(name: String): String = name.replace("运营商", "")

        /**
         * 敏感应用硬豁免包名（§10.5 N2-a 任务③）：这些应用的**全部通知**永不参与过滤。
         *
         * 精简原则：只豁免"误杀即灾难"的系统通信应用（短信/电话/拨号/来电界面）；
         * com.android.shell 刻意**不**豁免——它是 adb 测试通知通道，保留可测性。
         */
        private val EXEMPT_PACKAGES = setOf(  // 敏感应用豁免表
            "com.android.mms",  // 系统短信
            "com.android.phone",  // 电话
            "com.android.dialer",  // 拨号
            "com.android.incallui",  // 来电界面
            "com.android.sms"  // 部分ROM短信变体
        )  // 豁免包名集合

        /**
         * 反向护栏判定（纯函数）：受保护通知强制放行，优先级高于一切规则与模式。
         *
         * @param incoming 到达通知快照
         * @return true = 受保护（引擎必须放行，不进入规则匹配）
         */
        fun isProtectedByGuardrail(incoming: IncomingNotification): Boolean {  // 护栏判定方法
            if (incoming.packageName in EXEMPT_PACKAGES) return true  // 敏感应用全部豁免
            val hit = { kw: String -> incoming.title.contains(kw) || incoming.text.contains(kw) }  // 标题或正文包含
            if (GUARDRAIL_KEYWORDS.any(hit)) return true  // 强护栏
            return !isMarketingSource(incoming) && WEAK_GUARDRAIL_KEYWORDS.any(hit)  // 弱护栏不护营销来源
        }

        /**
         * 单条规则匹配判定（纯函数，无副作用）。
         *
         * @param rule 通知规则
         * @param incoming 到达通知快照
         * @return true = 命中（应执行 rule.action）
         */
        fun matches(rule: NotificationRule, incoming: IncomingNotification): Boolean {  // 匹配判定方法
            if (!rule.enabled) return false  // 禁用规则永不命中（evaluate 已过滤，此处双保险供直接调用方）
            if (rule.packageName.isNotEmpty() && rule.packageName != incoming.packageName) return false  // 规则限定包名且不一致
            if (rule.channelId.isNotEmpty() && rule.channelId != incoming.channelId) return false  // 规则限定渠道且不一致
            if (rule.channelNameKeywords.isNotEmpty() &&
                rule.channelNameKeywords.none { it.isNotBlank() && normalizedChannelName(incoming.channelName).contains(it.trim()) }
            ) return false  // 规则限定渠道名关键词且都不含
            if (rule.categories.isNotEmpty() && incoming.category !in rule.categories) return false  // 规则限定标准分类且不符
            if (rule.keywords.isEmpty()) return true  // 无关键词 = 应用/渠道级全量匹配
            return rule.keywords.any { kw -> keywordHit(kw, rule.caseInsensitive, incoming) }  // 任一关键词命中
        }

        /**
         * 关键词命中判定：标题或正文任一包含即命中。
         *
         * @param keyword 关键词（去空白后为空则忽略）
         * @param ignoreCase 是否忽略大小写
         * @param incoming 到达通知快照
         * @return true = 标题或正文包含该关键词
         */
        private fun keywordHit(keyword: String, ignoreCase: Boolean, incoming: IncomingNotification): Boolean {  // 关键词命中方法
            val kw = keyword.trim()  // 去空白
            if (kw.isEmpty()) return false  // 空关键词忽略
            if (ignoreCase) {  // 忽略大小写分支
                return incoming.title.contains(kw, ignoreCase = true) ||  // 标题包含（忽略大小写）
                        incoming.text.contains(kw, ignoreCase = true)  // 或正文包含（忽略大小写）
            }
            return incoming.title.contains(kw) || incoming.text.contains(kw)  // 区分大小写的包含匹配
        }
    }
}
