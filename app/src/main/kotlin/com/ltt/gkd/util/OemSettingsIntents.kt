package com.ltt.gkd.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * 国产 ROM 保活相关设置页直达（§5.64）。
 *
 * 自启动/后台清理没有公开查询或写入接口，只能把用户送到对应页面手动确认。
 * 显式组件在 ROM 升级后可能改名，故按候选列表逐个尝试，全部失败再退回应用详情页。
 */
object OemSettingsIntents {

    /**
     * 打开"自启动/后台启动"管理页。
     *
     * vivo 使用 `com.iqoo.secure.BGSTARTUPMANAGER`（系统暴露的 action，比写死类名更稳），
     * 其余厂商使用各家安全中心的已知入口。
     *
     * @return true 表示已成功拉起某个设置页
     */
    fun openAutoStart(context: Context): Boolean {
        val candidates = listOf(
            Intent("com.iqoo.secure.BGSTARTUPMANAGER"), // vivo / iQOO（实测可用）
            Intent().setComponent(
                ComponentName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
                )
            ), // vivo 备用显式入口
            Intent().setComponent(
                ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                )
            ), // ColorOS
            Intent().setComponent(
                ComponentName(
                    "com.oplus.safecenter",
                    "com.oplus.safecenter.permission.startup.StartupAppListActivity"
                )
            ), // OPlus 新版本
            Intent().setComponent(
                ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
            ), // MIUI/HyperOS
            Intent().setComponent(
                ComponentName(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                )
            ) // EMUI/HarmonyOS
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return true // 命中即返回
        }
        return false // 全部失败
    }

    /** 是否 vivo / iQOO 机型（"后台高耗电"体检项与冻结提醒只对它们有意义）。 */
    fun isVivo(): Boolean {
        val identity = "${android.os.Build.MANUFACTURER} ${android.os.Build.BRAND}".lowercase()
        return identity.contains("vivo") || identity.contains("iqoo")
    }

    /**
     * 打开 vivo「后台高耗电」管理页（2026-12-03 真机 V2618A / Android 17 dumpsys 查得）。
     *
     * 未允许时，无障碍被 i管家移除后约 5 秒进程即被冻结，自愈全部停摆。
     *
     * @return true 表示已成功拉起某个设置页
     */
    fun openBackgroundHighPower(context: Context): Boolean {
        val candidates = listOf(
            Intent("com.iqoo.powersaving.battery.high.power.jump"), // 系统暴露的 action
            Intent().setComponent(
                ComponentName("com.iqoo.powersaving", "com.iqoo.powersaving.BackgroundHighUsageActivity")
            ) // 显式组件备用
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return true
        }
        return false
    }

    /** 打开本应用详情页（兜底入口，用户可继续找权限/耗电设置）。 */
    fun openAppDetails(context: Context): Boolean = runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.isSuccess
}
