package com.ltt.gkd.notification.data  // 声明包名，通知管理数据层所在的包

import android.content.Context  // 导入 Context，读 assets 内置模式库
import com.ltt.gkd.util.Logger  // 导入日志工具
import com.ltt.gkd.util.globalAdapter  // 导入全局 Moshi 适配器扩展
import kotlinx.coroutines.Dispatchers  // 导入协程调度器
import kotlinx.coroutines.withContext  // 导入 withContext，IO 线程读 assets

/**
 * 拦截模式存储（§10.5 N2-a 任务②）。
 *
 * 职责：
 * 1. **内置模式库加载**：assets/notify/notify_modes.json 一次性解析进内存（App 生命周期缓存，
 *    模式切换只是切换引用不重复解析——性能决策见 §10.5 方案 4）；
 * 2. **规则组装**：`assemble` 把"当前模式的预置规则（应用 actionOverride）⊕ 用户自定义规则"
 *    合成喂给引擎的最终规则列表——这是模式体系的核心逻辑（引擎纯函数不动）。
 *
 * 组装规则（设计决策，2026-10-09）：
 * - 模式规则按 [NotificationMode.actionOverride] 覆盖动作（观察模式 → 全部 LOG_ONLY）；
 * - **用户自定义规则永远叠加**在任意模式之上；
 * - **用户规则优先级 +1000 提升**：用户显式创建的规则意图强于预置词库——
 *   例：用户建"某应用仅记录"规则观察，而预置电商词库会对该应用静默时，用户意图必须胜出
 *   （不提升会被预置的高 priority 覆盖，违背"自定义优先"直觉）。
 *
 * 护栏说明：反向护栏（验证码/支付等强制放行）在引擎层实现（任务③），
 * 优先级高于本类组装出的一切规则，本类不做拦截判定。
 */
class NotificationModeStore(private val context: Context) {  // 拦截模式存储类

    /** 内置模式库（懒加载一次，内存缓存；解析失败回退空库保证不崩）。 */
    private val library: NotificationModeLibrary by lazy { loadLibrary() }  // 懒加载模式库

    /** 全部预置模式（UI 模式选择条数据源）。解析失败返回空列表，UI 显示无模式可用。 */
    val modes: List<NotificationMode>  // 模式列表只读属性
        get() = library.modes  // 直接返回内存缓存

    /** 当前词库版本号（CDN 热更新比对用，N2 后续接入）。 */
    val version: Int  // 词库版本只读属性
        get() = library.version  // 返回内存缓存版本

    /**
     * 按模式 ID 取预置模式；不存在返回 null（UI 兜底显示无模式）。
     *
     * @param id 模式 ID（observe / smart / standard / strict）
     */
    fun mode(id: String): NotificationMode? = library.modes.firstOrNull { it.id == id }  // 查模式方法

    /**
     * 组装喂给引擎的最终规则列表（核心逻辑，模式体系的数据出口）。
     *
     * @param modeId 当前激活模式 ID；找不到对应模式时回退**仅用户规则**（预置失效不挡自定义）
     * @param userRules 用户自定义规则（DataStore 中的全量，enabled 与否原样传入由引擎过滤）
     * @return 模式规则（动作已覆盖 + 优先级原样）+ 用户规则（优先级 +1000 提升），顺序无关（引擎按优先级排序）
     */
    fun assemble(modeId: String, userRules: List<NotificationRule>): List<NotificationRule> {  // 组装方法
        val mode = mode(modeId)  // 查当前模式
        val presetRules = mode?.rules?.map { rule ->  // 模式存在：应用动作覆盖
            val overriddenAction = mode.actionOverride?.let { overrideName ->  // 模式级覆盖非空
                runCatching { NotificationActionType.valueOf(overrideName) }.getOrNull()  // 字符串转枚举（容错）
                    ?: rule.action  // 覆盖值非法时回退规则原动作（词库数据错误的防御）
            } ?: rule.action  // 无覆盖：规则原动作
            rule.copy(action = overriddenAction)  // 生成覆盖后的预置规则
        } ?: emptyList()  // 模式不存在（数据缺失/已下线）：预置回退为空，仅用户规则生效
        val promotedUserRules = userRules.map { it.copy(priority = it.priority + USER_PRIORITY_BOOST) }  // 用户规则优先级提升
        return presetRules + promotedUserRules  // 合并输出（引擎自排序）
    }

    /** 加载 assets 内置模式库（IO 线程，一次性；失败回退空库 + warn 日志）。 */
    private fun loadLibrary(): NotificationModeLibrary = runCatching {  // 加载方法（同步，懒加载首次调用线程执行）
        val json = context.assets.open(ASSET_PATH).bufferedReader().use { it.readText() }  // 读 assets 全文
        globalAdapter<NotificationModeLibrary>().fromJson(json) ?: NotificationModeLibrary()  // 解析，空回退默认
    }.getOrElse {  // 异常分支
        Logger.w("加载内置通知模式库失败", it)  // 记录失败（不崩）
        NotificationModeLibrary()  // 回退空库
    }

    companion object {  // 静态常量
        /** 内置模式库 assets 路径（独立 notify/ 目录，与内置规则 assets/rules/ 分离，§5.44；CDN 热更新后续接入同一格式）。 */
        private const val ASSET_PATH = "notify/notify_modes.json"  // assets 路径常量

        /** 用户规则优先级提升值：用户自定义意图永远胜过预置词库（设计决策见类注释）。 */
        const val USER_PRIORITY_BOOST = 1000  // 优先级提升常量（引擎排序按 priority 降序）
    }
}
