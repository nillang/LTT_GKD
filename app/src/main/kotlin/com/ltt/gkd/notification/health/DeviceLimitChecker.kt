package com.ltt.gkd.notification.health

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import com.ltt.gkd.service.A11yFixer

enum class LimitStatus { OK, WARN, UNKNOWN }

data class LimitCheck(val name: String, val status: LimitStatus, val detail: String)

/**
 * 后台限制自检。
 *
 * 能通过公开 API 判断的项（电池白名单、后台运行 AppOps、通知总开关、监听授权）直接检测；
 * 自启动、耗电管理、最近任务锁定没有公开查询接口，只在激进省电厂商上以 UNKNOWN 列出，
 * 交给用户手动确认——不假装检测，也不做特权写入。
 */
object DeviceLimitChecker {

    private val AGGRESSIVE_BRANDS = setOf(
        "oppo", "oneplus", "realme", "vivo", "iqoo", "xiaomi", "redmi", "huawei", "honor"
    )

    fun isAggressiveOem(): Boolean {
        val identity = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        return AGGRESSIVE_BRANDS.any { identity.contains(it) }
    }

    fun check(context: Context): List<LimitCheck> {
        val checks = mutableListOf<LimitCheck>()
        // 无障碍服务（2026-11-19）：vivo 会在银行/支付/密码/扫码/系统设置等界面主动关闭无障碍，
        // 这是系统安全保护而非应用故障，独立成行让用户能区分"没开"与"被系统临时停用"
        val a11yConnected = com.ltt.gkd.service.SkipAccessibilityService.instance != null
        val a11yEnabled = android.provider.Settings.Secure.getString(
            context.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )?.contains("${context.packageName}/") == true
        checks += LimitCheck(
            "无障碍服务",
            if (a11yConnected) LimitStatus.OK else LimitStatus.WARN,
            when {
                a11yConnected -> "运行中，广告跳过正常"
                a11yEnabled -> "已开启但未绑定（系统可能正在安全场景临时停用，离开后自动恢复）"
                else -> "未开启，广告跳过无法工作"
            }
        )

        val pm = context.getSystemService(PowerManager::class.java)
        checks += LimitCheck(
            "电池优化豁免",
            if (pm?.isIgnoringBatteryOptimizations(context.packageName) == true) LimitStatus.OK else LimitStatus.WARN,
            if (pm?.isIgnoringBatteryOptimizations(context.packageName) == true) "已加入白名单" else "未加入白名单，后台可能被限制"
        )

        val appOps = context.getSystemService(AppOpsManager::class.java)
        val backgroundAllowed = runCatching {
            @Suppress("DEPRECATION") // checkOpNoThrow 在 API 29+ 被标记废弃，但读模式语义稳定
            appOps?.checkOpNoThrow(
                // 该 op 字符串在部分编译 SDK 中未暴露为常量，使用系统定义值避免版本差异
                "android:run_any_in_background",
                context.applicationInfo.uid,
                context.packageName
            ) == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(true)
        checks += LimitCheck(
            "后台运行",
            if (backgroundAllowed) LimitStatus.OK else LimitStatus.WARN,
            if (backgroundAllowed) "允许后台运行" else "后台运行被限制"
        )

        val notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        checks += LimitCheck(
            "通知权限",
            if (notificationsEnabled) LimitStatus.OK else LimitStatus.WARN,
            if (notificationsEnabled) "已允许通知" else "通知被关闭，告警无法送达"
        )

        val listenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
        checks += LimitCheck(
            "通知使用权",
            if (listenerEnabled) LimitStatus.OK else LimitStatus.WARN,
            if (listenerEnabled) "已授权" else "未授权，通知监听无法绑定"
        )

        val shizukuAvailable = A11yFixer.isShizukuAvailable() // Shizuku 特权通道（§5.64）
        checks += LimitCheck(
            "Shizuku 特权通道",
            if (shizukuAvailable) LimitStatus.OK else LimitStatus.UNKNOWN,
            if (shizukuAvailable) "可用（免 adb 自动修复监听/无障碍）"
            else "未启用（可选；安装并授权 Shizuku 后无需 adb 即可自愈）"
        )

        if (isAggressiveOem()) {
            checks += LimitCheck("自启动", LimitStatus.UNKNOWN, "请在系统设置中允许小狐自启动")
            checks += LimitCheck("耗电管理", LimitStatus.UNKNOWN, "请将小狐设为“不限制”")
            checks += LimitCheck("最近任务锁定", LimitStatus.UNKNOWN, "请在最近任务中锁定小狐")
        }
        return checks
    }
}
