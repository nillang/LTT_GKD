package com.ltt.gkd.service

import android.os.Build

/**
 * 机型分品牌保活档案（2026-10-15 新增，参考 GKD 按厂商给保活指引的思路）。
 *
 * 背景：此前 SettingsScreen 的"后台保活"提示 3/4 写死了 ColorOS 路径，
 * 换机后指引失效；而各厂商杀后台的私有机制不同，指引必须跟机型走。
 *
 * 职责：
 * 1. **品牌识别**：读 [Build.MANUFACTURER]（比 Build.BRAND 更稳定，OEM 子品牌同厂复用），
 *    小写包含匹配——覆盖官方机 + 子品牌（Redmi/一加/realme/iQOO 等）；
 *    荣耀必须在华为之前判断（老荣耀机型 MANUFACTURER 也是 HUAWEI）；
 * 2. **指引输出**：每个品牌返回 [BrandKeepAliveProfile]（品牌显示名 + 2 条保活指引），
 *    供设置页"后台保活"区动态渲染提示 3/4（提示 1 加锁后台、提示 2 电池豁免是通用项，不在此列）。
 *
 * 设计约束：
 * - 纯内存读取（Build.MANUFACTURER 是静态字段），无 I/O 无反射，可在任意线程调用；
 * - 识别失败回退通用指引（永不返回空 tips，调用方无需判空）；
 * - 只做"指引文案"，不做自动跳转——各厂商自启动/耗电页均为未公开 API，
 *   ComponentName 硬编码在不同 OS 版本上极易失效（GKD 同样只给文字指引）。
 */

/** 单个品牌的保活档案：品牌显示名 + 保活指引列表。 */
data class BrandKeepAliveProfile( // 品牌保活档案数据类
    val brandName: String, // 品牌显示名（如"ColorOS/OPPO"，用于界面展示）
    val tips: List<String> // 保活指引列表（约定恰好 2 条，对应设置页提示 3/4）
)

object KeepAliveProfiles { // 分品牌保活档案对象（纯 JVM 可单测）

    /** 通用兜底指引：识别不出的品牌走这套（AOSP 标准路径表述）。 */
    private val GENERIC = BrandKeepAliveProfile( // 通用档案
        brandName = "通用", // 品牌显示名
        tips = listOf( // 两条通用指引
            "允许小狐自启动（设置 → 应用 → 小狐 → 权限管理）", // 自启动
            "关闭小狐的电池优化（设置 → 应用 → 小狐 → 电池 → 无限制）" // 电池 unrestricted
        )
    )

    /** ColorOS 系（OPPO/一加/realme）：私有"应用速冻/睡眠待机"是凌晨被杀元凶。 */
    private val COLOR_OS = BrandKeepAliveProfile( // ColorOS 档案
        brandName = "ColorOS", // 品牌显示名
        tips = listOf( // 两条指引
            "允许小狐自启动（设置 → 应用管理 → 小狐 → 自动启动）", // 自启动
            "允许完全后台行为（设置 → 电池 → 应用耗电管理 → 小狐 → 允许自启动 + 完全允许后台行为）" // 凌晨被杀专项
        )
    )

    /** MIUI/澎湃 OS 系（小米/红米）：省电策略默认"智能限制后台"。 */
    private val MIUI = BrandKeepAliveProfile( // MIUI 档案
        brandName = "MIUI/澎湃OS", // 品牌显示名
        tips = listOf( // 两条指引
            "允许小狐自启动（设置 → 应用设置 → 应用管理 → 小狐 → 自启动）", // 自启动
            "省电策略改为无限制（设置 → 应用管理 → 小狐 → 省电策略 → 无限制）" // 省电策略
        )
    )

    /** OriginOS/Funtouch 系（vivo/iQOO）：后台高耗电默认拦截。 */
    private val ORIGIN_OS = BrandKeepAliveProfile( // OriginOS 档案
        brandName = "OriginOS", // 品牌显示名
        tips = listOf( // 两条指引
            "允许小狐自启动（i管家 → 应用管理 → 权限管理 → 自启动 → 允许小狐）", // 自启动
            "允许后台耗电（设置 → 电池 → 后台耗电管理 → 小狐 → 允许后台耗电；旧版系统称「后台高耗电」）" // 2026-12-03 V2618A/Android 17 实机路径
        )
    )

    /** HarmonyOS/EMUI 系（华为）：启动管理默认"自动管理"会冻结后台活动。 */
    private val HARMONY_OS = BrandKeepAliveProfile( // 华为档案
        brandName = "HarmonyOS", // 品牌显示名
        tips = listOf( // 两条指引
            "启动管理改为手动管理（设置 → 应用和服务 → 应用启动管理 → 小狐 → 手动管理）", // 手动管理
            "手动管理中允许：自启动 + 关联启动 + 后台活动" // 三开关全开
        )
    )

    /** MagicOS 系（荣耀）：独立品牌但沿用华为式"启动管理"交互。 */
    private val MAGIC_OS = BrandKeepAliveProfile( // 荣耀档案
        brandName = "MagicOS", // 品牌显示名
        tips = listOf( // 两条指引
            "启动管理改为手动管理（设置 → 应用 → 应用启动管理 → 小狐 → 手动管理）", // 手动管理
            "允许自启动和后台运行后，再到电池设置关闭对小狐的自动优化" // 电池优化
        )
    )

    /** One UI 系（三星）：深度休眠会把长期不用的应用彻底断网杀进程。 */
    private val ONE_UI = BrandKeepAliveProfile( // 三星档案
        brandName = "One UI", // 品牌显示名
        tips = listOf( // 两条指引
            "把小狐移出深度休眠列表（设置 → 电池 → 背景使用限制 → 深度休眠应用程序）", // 深度休眠
            "未使用应用程序休眠设置中停用自动休眠（设置 → 电池 → 背景使用限制）" // 自动休眠
        )
    )

    /** Flyme 系（魅族）：权限管理入口在手机管家里。 */
    private val FLYME = BrandKeepAliveProfile( // 魅族档案
        brandName = "Flyme", // 品牌显示名
        tips = listOf( // 两条指引
            "允许自启动与后台保活（手机管家 → 应用管理 → 小狐 → 权限管理）", // 权限管理
            "省电模式白名单中加入小狐（手机管家 → 省电模式）" // 省电白名单
        )
    )

    /**
     * 取当前机型的保活档案（识别失败回退通用档案，永不返回空 tips）。
     *
     * 匹配顺序注意：荣耀必须先于华为判断（老荣耀机型 MANUFACTURER 同为 HUAWEI）；
     * 一加/realme 的 MANUFACTURER 分别是 OnePlus/realme（部分新机型报 OPLUS），与 OPPO 归入 ColorOS。
     *
     * @return 当前品牌档案（brandName + 2 条指引）
     */
    fun current(): BrandKeepAliveProfile { // 品牌识别入口
        val m = (Build.MANUFACTURER ?: "").lowercase() // 厂商字段小写化（null 防御）
        return when { // 小写包含匹配（覆盖子品牌与拼写变体）
            m.contains("honor") -> MAGIC_OS // 荣耀（必须先于华为判断）
            m.contains("huawei") -> HARMONY_OS // 华为
            m.contains("xiaomi") || m.contains("redmi") -> MIUI // 小米/红米
            m.contains("oppo") || m.contains("oneplus") || // OPPO/一加
                    m.contains("realme") || m.contains("oplus") -> COLOR_OS // realme/OPLUS 归 ColorOS
            m.contains("vivo") || m.contains("iqoo") -> ORIGIN_OS // vivo/iQOO
            m.contains("samsung") -> ONE_UI // 三星
            m.contains("meizu") -> FLYME // 魅族
            else -> GENERIC // 未知品牌回退通用指引
        }
    }
}
