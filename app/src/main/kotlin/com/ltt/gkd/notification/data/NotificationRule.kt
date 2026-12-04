package com.ltt.gkd.notification.data

import com.squareup.moshi.JsonClass

/**
 * 通知处理动作类型（§10.3 规则模型）。
 *
 * - [SILENCE]：毫秒级静默——立即 cancelNotification() 取消通知（治标，接近无闪）
 * - [DISMISS]：记录后清除——与 SILENCE 的区别在于历史里显式标注"已清除"（语义留 N2 细分）
 * - [LOG_ONLY]：仅记录不动作——用于纯观察规则（先看命中率再决定是否静默）
 * - [CHANNEL_ADVICE]：渠道关闭建议——不取消通知，累计渠道营销特征后引导用户跳系统渠道设置（治本零闪烁）
 */
enum class NotificationActionType {  // 通知动作枚举
    SILENCE,  // 静默取消
    DISMISS,  // 记录并清除
    LOG_ONLY,  // 仅记录
    CHANNEL_ADVICE  // 渠道关闭建议
}

/**
 * 通知过滤规则（§10.3 规则模型，MVP 纯规则引擎）。
 *
 * 匹配语义（与广告跳过规则对齐的"包名 → 条件 → 动作"三段式）：
 * - [packageName] 为空 = 任意应用；非空 = 精确包名匹配
 * - [channelId] 为空 = 任意渠道；非空 = 精确渠道 ID 匹配（Android 8+ NotificationChannel）
 * - [keywords] 为空 = 该应用/渠道的全部通知都命中（应用级开关即由空关键词规则实现）；
 *   非空 = 标题或正文中任一关键词包含命中即命中（不区分字段，N2 再细分 title/text）
 * - 多条规则命中时按 [priority] 降序取首条执行（与 RuleEngine 语义一致）
 * - [throttleMs]：同包名节流窗口——通知风暴（如群聊刷屏）内不重复执行动作，防打扰
 *
 * MVP 阶段规则来源为用户本地规则（NotificationRuleStore，DataStore 单键 JSON 数组）；
 * N2 阶段接入三源合并（内置 assets/rules/notify.json + 订阅 CDN），字段向前兼容。
 */
@JsonClass(generateAdapter = true)  // 标记 Moshi 自动生成 JSON 适配器（KSP）
data class NotificationRule(  // 通知过滤规则数据类
    val id: String,  // 规则唯一 ID（本地生成：时间戳 36 进制 + 随机数）
    val name: String,  // 规则显示名称
    val packageName: String = "",  // 目标应用包名，空 = 任意应用
    val channelId: String = "",  // 目标渠道 ID，空 = 任意渠道
    val enabled: Boolean = true,  // 规则启用开关
    val priority: Int = 50,  // 优先级，多规则命中时降序取首条
    val throttleMs: Long = 3000L,  // 同包名节流窗口（毫秒），0 = 不节流
    val keywords: List<String> = emptyList(),  // 标题/正文关键词（包含匹配），空 = 全部通知
    val caseInsensitive: Boolean = true,  // 关键词忽略大小写
    val action: NotificationActionType = NotificationActionType.SILENCE,  // 命中后的处理动作
    val channelNameKeywords: List<String> = emptyList(),  // 渠道显示名关键词（任一包含即满足），空 = 不限（跨品牌，2026-12-04）
    val categories: List<String> = emptyList()  // Notification.category 白名单（如 promo），空 = 不限
)

/**
 * 通知历史记录（§10.3 隐私红线约束下的本地存储）。
 *
 * 隐私边界（对齐 §1.3 安全哲学与 §10.3 第 3 条）：
 * - title/text 仅保存在应用私有目录 filesDir/notify/history.jsonl（本地，不上云、不进 Logger）
 * - 日志输出只允许包名 + 渠道 + 动作（Logger 侧由调用方保证，本模型不做约束）
 * - clear() 清理即删，无任何云端回收站
 */
@JsonClass(generateAdapter = true)  // 标记 Moshi 自动生成 JSON 适配器（KSP）
data class NotificationRecord(  // 通知历史记录数据类
    val appName: String,  // 应用显示名（通知到达时由调用方解析后传入）
    val packageName: String,  // 来源应用包名
    val channelId: String = "",  // 渠道 ID（Android 8+，低版本为空）
    val channelName: String = "",  // 渠道显示名（无渠道或低版本为空）
    val title: String = "",  // 通知标题（仅本地历史，绝不进日志/云端）
    val text: String = "",  // 通知正文（仅本地历史，绝不进日志/云端）
    val action: String,  // 处理结果：SILENCED / DISMISSED / LOGGED / ADVICE / PASSED
    val ruleId: String = "",  // 命中的规则 ID（PASSED 时为空）
    val timestamp: Long  // 通知到达时间戳
)
