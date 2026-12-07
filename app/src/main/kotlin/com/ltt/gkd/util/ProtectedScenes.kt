package com.ltt.gkd.util

/**
 * 敏感场景包名清单（方案 A：敏感界面内跳过无效修复）。
 *
 * 背景（docs/方案/方案-无障碍掉绑根因-2026-11-19.md）：
 * OriginOS 在进入银行 / 支付 / 密码 / 扫码 / 系统设置等界面时会移除第三方无障碍服务，
 * 并撤销应用随后 225~668ms 内写入的启用列表。在用户离开该界面之前反复写入只会
 * 触发更多撤销、拉高厂商风险计数，因此这些界面内应主动跳过写入，等离开后再修。
 *
 * 判定使用**前缀匹配**：一条清单项即可覆盖同一厂商的多个包（如 `com.icbc` 覆盖工行系列）。
 * 本对象为纯函数，无 Android 依赖，可直接单测（ProtectedScenesTest）。
 */
object ProtectedScenes {

    /**
     * 受保护的包名前缀。
     *
     * 收录原则：厂商会在其中主动停用无障碍的界面类型——
     * 系统设置/权限管理、主流银行、主流支付、密码管理器、应用安装器。
     * 刻意**不收录**微信等通用社交应用：它们日常使用频繁，若整体跳过会显著拖慢恢复。
     */
    private val PROTECTED_PREFIXES = listOf(
        // 系统设置 / 权限 / 安装器（系统在此类界面内必然执行安全策略）
        "com.android.settings",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.vivo.permissionmanager",
        "com.vivo.settings",
        // 2026-12-04：i管家内置 acc_ctrl_config.json 的监控应用；vivo 钱包属支付应用（实测进入即移除）
        "com.vivo.safecenter",
        "com.iqoo.secure",
        "com.iqoo.fileutils",
        "com.vivo.wallet",
        // 银行（工/建/农/中/交/光大/招商/浦发/中信/平安/兴业/邮储）
        "com.icbc",
        "com.chinamworld.main",
        "com.android.bankabc",
        "com.boc.bocsoft",
        "com.bankcomm",
        "com.cebbank",
        "com.cmbchina",
        "com.spdb",
        "com.ecitic.bank",
        "com.pingan.paces",
        "com.cib.bank",
        "com.psbc",
        // 支付
        "com.eg.android.AlipayGphone",
        "com.unionpay",
        // 密码管理器
        "com.x8bit.bitwarden",
        "com.bitwarden",
        "com.lastpass.lpandroid",
        "com.onepassword.android"
    )

    /**
     * 判断前台包名是否属于敏感场景。
     *
     * @param packageName 前台应用包名；null/空 时返回 false（拿不到证据就不拦截，宁可多修一次）
     * @return true 表示应跳过本次修复写入
     */
    fun isProtected(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        if (packageName in learned) return true // 自动学会的场景
        return PROTECTED_PREFIXES.any { packageName.startsWith(it) }
    }

    /**
     * 是否"仅因自动学习"而受保护（2026-12-07）：这类场景可能误判，跳过写入后快速重试、按写回结果降级；
     * 静态清单内的场景（设置/钱包/银行）确实会持续移除，仍等离开后再写。
     */
    fun isLearnedOnly(packageName: String?): Boolean {
        if (packageName.isNullOrBlank() || packageName !in learned) return false
        return PROTECTED_PREFIXES.none { packageName.startsWith(it) }
    }

    /** 自动学会的场景（[com.ltt.gkd.service.LearnedScenes] 写入）。 */
    @Volatile
    var learned: Set<String> = emptySet()
}
