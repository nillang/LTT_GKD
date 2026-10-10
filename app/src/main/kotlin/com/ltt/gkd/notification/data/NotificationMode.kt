package com.ltt.gkd.notification.data  // 声明包名，通知管理数据层所在的包

import com.squareup.moshi.JsonClass  // 导入 Moshi JsonClass 注解，自动生成 JSON 适配器

/**
 * 拦截模式（§10.5 N2-a）：一组预置规则的命名集合 + 模式级策略。
 *
 * 模式体系设计要点：
 * - 模式 = 规则集选择器：引擎纯函数不动，服务层按当前模式 ID 取预置规则喂给引擎；
 * - [actionOverride] 模式级动作覆盖：观察模式的核心实现——同一套智能模式词库，
 *   但所有规则动作被覆盖为 LOG_ONLY（仅记录不动通知），用户先"观察会拦什么"再决定升级；
 * - [warnings] 严格模式警示文案：切换 UI 显示确认（唯一需要确认的切换）；
 * - 用户自定义规则永远叠加在任意模式之上（组装逻辑见 NotificationModeStore）。
 *
 * @param id 模式唯一 ID（observe / smart / standard / strict）
 * @param name 模式显示名
 * @param description 模式说明（一句话定位，UI 展示）
 * @param actionOverride 模式级动作覆盖（NotificationActionType.name；null = 不覆盖，规则动作原样生效）
 * @param warnings 切换警示文案（null = 无需确认；非 null 时 UI 切换前弹确认）
 * @param rules 该模式的预置规则集（完全复用 [NotificationRule] 模型，字段零改动）
 */
@JsonClass(generateAdapter = true)  // 标记 Moshi 自动生成 JSON 适配器（KSP）
data class NotificationMode(  // 拦截模式数据类
    val id: String,  // 模式唯一 ID
    val name: String,  // 模式显示名
    val description: String = "",  // 模式说明
    val actionOverride: String? = null,  // 模式级动作覆盖（null = 不覆盖）
    val warnings: String? = null,  // 切换警示文案（null = 无需确认）
    val rules: List<NotificationRule> = emptyList()  // 预置规则集
)

/**
 * 模式库（§10.5 N2-a）：内置预置模式库的根结构。
 *
 * 分发策略（2026-10-09 决策）：初始词库**先内置随 APK 发布**
 * （assets/notify/notify_modes.json，§5.44 移出内置规则目录），观察一周真实误杀率后再上
 * static/rules/ CDN 热更新——内置与 CDN 同一格式，[version] 供热更新比对。
 *
 * @param version 词库版本号（热更新比对用，递增）
 * @param modes 模式列表（3 模式：smart / standard / strict，§5.46 观察模式移除）
 */
@JsonClass(generateAdapter = true)  // 标记 Moshi 自动生成 JSON 适配器（KSP）
data class NotificationModeLibrary(  // 模式库根结构数据类
    val version: Int = 1,  // 词库版本号
    val modes: List<NotificationMode> = emptyList()  // 模式列表
) {
    companion object {  // 静态常量
        /** 默认起步模式：观察模式（新用户强制从这里开始，先观察后拦截，§10.5 决策 1）。 */
        const val DEFAULT_MODE_ID = "smart"  // 默认模式 ID 常量（§5.46：观察模式移除后默认智能）
    }
}
