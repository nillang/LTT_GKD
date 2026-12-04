package com.ltt.gkd.accessibility

import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule

/**
 * 跳过决策的纯逻辑（R-M11）。
 *
 * 从 [WindowEventProcessor] 中抽出"是否忽略事件、是否仍处开屏窗口、哪些规则生效、
 * "等判断。
 * 这里不触碰 Android 节点树、不读磁盘、不 delay，可在 JVM 单测中覆盖全部分支。
 */
object SkipOrchestrator {

    /** 系统 UI/核心包名前缀：这些界面永不参与"跳广告"，硬排除防误点（不依赖可变白名单）。 */
    private val SYSTEM_UI_PREFIXES = setOf(  // 系统界面包名前缀集合
        "com.android.systemui",  // 系统UI（状态栏/任务栏/最近任务/通知）
        "com.android.launcher",  // 桌面启动器
        "com.android.settings",  // 系统设置
        "com.android.incallui",  // 通话界面
        "com.coloros",  // ColorOS 系统组件（截屏/智能侧边栏/时钟等）
        "com.oplus",  // OPPO 系统组件（相机/账号/天气等）
        "com.heytap",  // heytap/ColorOS 系统组件
        // §5.62：vivo OriginOS 系统骨架（白名单不再整体收纳系统应用，这里做兜底硬排除）
        "com.bbk.launcher",  // vivo 桌面
        "com.bbk.launcher2",  // vivo 桌面（实际包名带 2，前缀匹配覆盖不到，单独列出）
        "com.vivo.recents",  // vivo 最近任务
        "com.vivo.systemuiplugin",  // vivo 系统 UI 插件（状态栏/控制中心）
        "com.vivo.permissionmanager",  // vivo 权限管理弹窗
        "com.vivo.setupwizard",  // vivo 开机向导（含"跳过"按钮）
        "com.vivo.upslide",  // vivo 上滑服务（5 天 7134 行事件噪音，无跳过价值）
    )

    /**
     * 判断包名是否属于系统 UI 界面（O(1) 前缀匹配，无 IO）。
     *
     * 从 [WindowEventProcessor] 抽出的纯判定。
     */
    fun isSystemUi(pkg: String): Boolean =
        SYSTEM_UI_PREFIXES.any { pkg == it || pkg.startsWith("$it.") }

    /** 事件被忽略的原因。 */
    enum class IgnoreReason {
        /** 需要处理。 */
        NONE,
        /** 本应用自身窗口（防自点死循环）。 */
        SELF,
        /** 系统界面（桌面/设置/系统 UI）。 */
        SYSTEM_UI,
        /** 用户白名单。 */
        WHITELIST
    }

    /**
     * 事件是否应被忽略。
     *
     * @param selfPackage 本应用包名
     * @param systemUi 是否系统界面（由调用方按前缀表判断）
     * @param whitelisted 是否在白名单
     */
    fun ignoreReason(
        pkg: String,
        selfPackage: String,
        systemUi: Boolean,
        whitelisted: Boolean
    ): IgnoreReason = when {
        pkg == selfPackage -> IgnoreReason.SELF
        systemUi -> IgnoreReason.SYSTEM_UI
        whitelisted -> IgnoreReason.WHITELIST
        else -> IgnoreReason.NONE
    }

    /** 是否仍处于开屏窗口（窗口内且本次未成功跳过）。 */
    fun isInSplashWindow(now: Long, foregroundAt: Long, skipped: Boolean, windowMs: Long): Boolean =
        (now - foregroundAt) <= windowMs && !skipped

    /**
     * 过滤本次事件真正可执行的规则。
     *
     * 关键词规则（TEXT/DESC）只在开屏窗口内生效，避免应用内页误点；
     * 精确 ID 规则不受时间窗限制。
     */
    fun effectiveCandidates(candidates: List<Rule>, inSplashWindow: Boolean): List<Rule> =
        candidates.filter { it.match.type == MatchType.ID || inSplashWindow }

}
