package com.ltt.gkd.ui.status

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import com.ltt.gkd.App
import com.ltt.gkd.notification.health.ListenerFixer
import com.ltt.gkd.notification.health.ListenerHealthCoordinator
import com.ltt.gkd.notification.health.ListenerHealthStore
import com.ltt.gkd.notification.health.ListenerSettingsIntent
import com.ltt.gkd.notification.service.FoxNotificationListener
import com.ltt.gkd.service.A11yFixer
import com.ltt.gkd.service.FreezeProbe
import com.ltt.gkd.service.ShizukuController
import com.ltt.gkd.service.SkipAccessibilityService
import com.ltt.gkd.ui.components.FoxStatus
import com.ltt.gkd.util.ForegroundResolver
import com.ltt.gkd.util.OemSettingsIntents
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 检查项分组：连接（服务是否在线）/ 权限（系统设置是否到位）。 */
enum class CheckGroup { CONNECTION, PERMISSION }

/**
 * 一项服务检查。
 *
 * @param manualKey 系统不提供查询接口的项：用户手动确认的持久化键（勾选后视为通过）
 * @param optional 可选项不计入"需处理"
 */
data class ServiceCheck(
    val key: String,
    val group: CheckGroup,
    val title: String,
    val detail: String,
    val status: FoxStatus,
    val optional: Boolean = false,
    val actionLabel: String? = null,
    val action: ((Context) -> Unit)? = null,
    val manualKey: String? = null,
    val confirmed: Boolean = false
)

/**
 * 服务状态检查（2026-12-04 合并原「保活体检」与「服务健康」）。
 *
 * 检测原则沿用旧页面：有公开 API 的项真实检测；自启动/最近任务锁/vivo 后台耗电没有查询接口，
 * 由用户手动确认；不通过特权通道写设置来伪造"已通过"。
 */
object ServiceChecks {

    /** 需处理数量：必需项中未通过（WARN）或待确认（MANUAL）的项。 */
    fun pendingCount(items: List<ServiceCheck>): Int = items.count { !it.optional && it.status != FoxStatus.OK }

    /** 组装全部检查项（每次实时取状态，不缓存）。 */
    fun build(context: Context, confirmed: Set<String>): List<ServiceCheck> {
        val a11yEnabled = a11yEnabledInSettings(context)
        val a11yConnected = SkipAccessibilityService.instance != null
        // vivo 会周期性解绑再重绑：已启用 + 60 秒内连接过即视为可用（2026-11-19 真机实证）
        val recentlyConnected = SkipAccessibilityService.lastConnectedAt > 0L &&
            SystemClock.elapsedRealtime() - SkipAccessibilityService.lastConnectedAt < 60_000L
        val a11yOk = a11yConnected || (a11yEnabled && recentlyConnected)
        val listenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        val listenerConnected = FoxNotificationListener.instance != null
        val health = ListenerHealthStore.of(context).snapshot()
        val batteryExempt = context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true
        val notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val usageAccess = ForegroundResolver.hasUsageAccess(context)
        val shizukuInstalled = isPackageInstalled(context, SHIZUKU_PACKAGE)
        val shizukuNeedsGrant = ShizukuController.isBinderAlive() && !ShizukuController.hasPermission()
        val secureGranted = A11yFixer.hasSecureSettingsPermission(context)

        fun manual(key: String) = key in confirmed

        return listOfNotNull(
            ServiceCheck(
                key = "a11y", group = CheckGroup.CONNECTION, title = "无障碍服务",
                detail = when {
                    a11yConnected -> "已连接，正在自动跳过广告"
                    a11yOk -> "已开启，系统正在重新绑定（正常抖动）"
                    a11yEnabled -> "已开启，正在绑定服务（通常 5~8 秒）"
                    else -> "未开启，广告跳过无法工作"
                },
                status = if (a11yOk) FoxStatus.OK else FoxStatus.WARN,
                actionLabel = if (a11yOk) null else "去开启",
                action = if (a11yOk) null else ::openA11ySettings
            ),
            ServiceCheck(
                key = "listener", group = CheckGroup.CONNECTION, title = "通知监听",
                detail = when {
                    !listenerEnabled -> "未授权通知使用权，通知拦截不可用"
                    listenerConnected -> "运行中 · 最近连接 ${formatTime(health.lastConnectedAt)} · 累计断开 ${health.disconnectCount} 次"
                    else -> "已授权但未运行 · 最近原因：${health.lastReason.ifEmpty { "-" }}"
                },
                status = if (listenerEnabled && listenerConnected) FoxStatus.OK else FoxStatus.WARN,
                // 通知拦截是可选功能：未授权时不计入"需处理"，已授权却断开才算
                optional = !listenerEnabled,
                actionLabel = when {
                    !listenerEnabled -> "去授权"
                    !listenerConnected -> "立即重绑"
                    else -> null
                },
                action = when {
                    !listenerEnabled -> ::openListenerSettings
                    !listenerConnected -> ::rebindListener
                    else -> null
                }
            ),
            ServiceCheck(
                key = "post_notifications", group = CheckGroup.PERMISSION, title = "通知权限",
                detail = if (notificationsEnabled) "已允许" else "已关闭，掉线提醒与跳过提示无法送达",
                status = if (notificationsEnabled) FoxStatus.OK else FoxStatus.WARN,
                actionLabel = if (notificationsEnabled) null else "去设置",
                action = if (notificationsEnabled) null else ::openAppNotificationSettings
            ),
            ServiceCheck(
                key = "battery", group = CheckGroup.PERMISSION, title = "电池 / 耗电",
                detail = when {
                    batteryExempt -> "不受电池优化限制"
                    manual("battery") -> "已手动确认为「不限制」"
                    else -> "请把耗电策略设为「不限制」"
                },
                status = if (batteryExempt || manual("battery")) FoxStatus.OK else FoxStatus.WARN,
                actionLabel = if (batteryExempt) null else "去设置",
                action = if (batteryExempt) null else ::requestIgnoreBatteryOptimizations,
                // 厂商"不限制"不写入 AOSP 白名单时，允许用户确认
                manualKey = if (batteryExempt) null else "battery",
                confirmed = manual("battery")
            ),
            ServiceCheck(
                key = "autostart", group = CheckGroup.PERMISSION, title = "自启动",
                detail = if (manual("autostart")) "已确认开启" else "系统不提供查询接口，开启后勾选「我已设置」",
                status = if (manual("autostart")) FoxStatus.OK else FoxStatus.MANUAL,
                actionLabel = "去设置", action = ::openAutoStart,
                manualKey = "autostart", confirmed = manual("autostart")
            ),
            ServiceCheck(
                key = "recents", group = CheckGroup.PERMISSION, title = "最近任务锁",
                detail = if (manual("recents")) "已确认加锁" else "在最近任务界面下拉小狐卡片加锁，防一键清理",
                status = if (manual("recents")) FoxStatus.OK else FoxStatus.MANUAL,
                manualKey = "recents", confirmed = manual("recents")
            ),
            // vivo 专属：未允许时无障碍被移除约 5 秒后进程即被冻结（2026-11-30 真机实证）
            ServiceCheck(
                key = FreezeProbe.MANUAL_KEY, group = CheckGroup.PERMISSION, title = "后台耗电（vivo）",
                detail = if (manual(FreezeProbe.MANUAL_KEY)) "已确认；若检测到仍被冻结会自动取消勾选"
                else "设置 → 电池 → 后台耗电管理，把小狐设为「允许后台耗电」",
                status = if (manual(FreezeProbe.MANUAL_KEY)) FoxStatus.OK else FoxStatus.MANUAL,
                actionLabel = "去设置", action = ::openBackgroundPower,
                manualKey = FreezeProbe.MANUAL_KEY, confirmed = manual(FreezeProbe.MANUAL_KEY)
            ).takeIf { OemSettingsIntents.isVivo() },
            ServiceCheck(
                key = "usage", group = CheckGroup.PERMISSION, title = "使用情况访问",
                detail = if (usageAccess) "已授予：在银行/支付/设置页不做无效修复，恢复更快"
                else "可选：授予后掉线恢复更准确",
                status = if (usageAccess) FoxStatus.OK else FoxStatus.MANUAL,
                optional = true,
                actionLabel = if (usageAccess) null else "去授权",
                action = if (usageAccess) null else ::openUsageAccessSettings
            ),
            ServiceCheck(
                key = "shizuku", group = CheckGroup.PERMISSION, title = "Shizuku",
                detail = when {
                    shizukuNeedsGrant -> "已运行但未授权：授权后小狐会获得自动恢复所需的权限"
                    secureGranted && shizukuInstalled -> "小狐已获得所需权限，可以卸载 Shizuku（权限会保留）"
                    secureGranted -> "不需要：小狐已获得自动恢复所需的权限"
                    else -> "可选：没有电脑时，用它一次性授予自动恢复权限"
                },
                status = if (secureGranted) FoxStatus.OK else FoxStatus.MANUAL,
                optional = true,
                actionLabel = when {
                    shizukuNeedsGrant -> "授权"
                    secureGranted && shizukuInstalled -> "去卸载"
                    else -> null
                },
                action = when {
                    shizukuNeedsGrant -> { ctx -> requestShizuku(ctx) }
                    secureGranted && shizukuInstalled -> { ctx -> openUninstall(ctx, SHIZUKU_PACKAGE) }
                    else -> null
                }
            )
        )
    }

    // ---------------- 动作 ----------------

    private fun openA11ySettings(context: Context) {
        Toast.makeText(context, "请在列表中点开小狐，并选择「允许」", Toast.LENGTH_LONG).show()
        start(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), "当前系统无法打开无障碍设置")
    }

    private fun openListenerSettings(context: Context) {
        Toast.makeText(context, "请在列表里找到小狐并允许通知使用权", Toast.LENGTH_LONG).show()
        if (runCatching { context.startActivity(ListenerSettingsIntent.create(context)) }.isFailure) {
            start(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), "当前系统无法打开通知使用权设置")
        }
    }

    /** 立即重绑通知监听：有特权通道先用系统命令（vivo 上 requestRebind 已被证伪），再请求系统重绑并复查。 */
    private fun rebindListener(context: Context) {
        App.get().appScope.launch {
            if (ListenerFixer.canFix(context)) ListenerFixer.forceFix(context, "status_page")
            ListenerHealthCoordinator.requestRebindNow(context, "status_page")
            delay(4_000L)
            val healthy = ListenerHealthCoordinator.check(context, "status_page_verify")
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                Toast.makeText(context, if (healthy) "通知监听已恢复" else "仍未连接，可去系统设置重新授权", Toast.LENGTH_SHORT).show()
            }
        }
        Toast.makeText(context, "正在重绑，约 4 秒后复查", Toast.LENGTH_SHORT).show()
    }

    private fun openAppNotificationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        if (runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) {
            OemSettingsIntents.openAppDetails(context)
        }
    }

    private fun requestIgnoreBatteryOptimizations(context: Context) {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:${context.packageName}"))
        if (runCatching { context.startActivity(direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) {
            start(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), "请在系统设置中手动关闭电池优化")
        }
    }

    private fun openAutoStart(context: Context) {
        if (!OemSettingsIntents.openAutoStart(context)) {
            OemSettingsIntents.openAppDetails(context)
            Toast.makeText(context, "未找到自启动页，请在应用详情中查找", Toast.LENGTH_LONG).show()
        }
    }

    private fun openBackgroundPower(context: Context) {
        if (!OemSettingsIntents.openBackgroundHighPower(context)) {
            OemSettingsIntents.openAppDetails(context)
            Toast.makeText(context, "未找到后台耗电管理页，请在 设置 → 电池 中查找", Toast.LENGTH_LONG).show()
        }
    }

    private fun openUsageAccessSettings(context: Context) {
        Toast.makeText(context, "请在列表中找到小狐，打开「使用情况访问」", Toast.LENGTH_LONG).show()
        start(context, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS), "当前系统无法打开使用情况访问页")
    }

    private fun requestShizuku(context: Context) {
        if (!ShizukuController.requestPermission()) {
            Toast.makeText(context, "未检测到 Shizuku 服务，请先启动 Shizuku", Toast.LENGTH_LONG).show()
        }
    }

    private fun openUninstall(context: Context, pkg: String) {
        val direct = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))
        if (runCatching { context.startActivity(direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) {
            start(
                context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")),
                "无法打开卸载页，请到系统设置中卸载"
            )
        }
    }

    private fun start(context: Context, intent: Intent, failMsg: String) {
        if (runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) {
            Toast.makeText(context, failMsg, Toast.LENGTH_LONG).show()
        }
    }

    // ---------------- 检测 ----------------

    /** 系统视角的无障碍启用状态（列表字符串滞后时退回 AccessibilityManager）。 */
    private fun a11yEnabledInSettings(context: Context): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        if (enabled.contains("${context.packageName}/")) return true
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        val list = am?.getEnabledAccessibilityServiceList(
            android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        ) ?: return false
        return list.any { it.resolveInfo.serviceInfo.packageName == context.packageName }
    }

    private fun isPackageInstalled(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    private fun formatTime(value: Long): String =
        if (value <= 0L) "从未" else SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(value))

    /** Shizuku 官方包名（社区分支沿用同一 appId）。 */
    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
}
