package com.ltt.gkd.ui.guide

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ltt.gkd.App
import com.ltt.gkd.notification.service.FoxNotificationListener
import com.ltt.gkd.service.A11yFixer
import com.ltt.gkd.service.SkipAccessibilityService
import com.ltt.gkd.ui.health.ListenerHealthActivity
import com.ltt.gkd.ui.theme.LTTGKDTheme
import com.ltt.gkd.util.OemSettingsIntents
import kotlinx.coroutines.launch

/**
 * 保活体检引导页（方案：docs/方案/方案-保活体检引导-2026-11-19.md）。
 *
 * 把分散在设置页/健康页/告警通知里的保活知识收敛为一张可执行清单：
 * 每项给出"检测结果 + 一键去哪开"，从系统页返回后 ON_RESUME 自动刷新。
 *
 * 检测原则（沿用 DeviceLimitChecker 的既有约定）：
 * - 有公开 API 的项真实检测（无障碍、通知使用权、电池豁免、通知权限、Shizuku）；
 * - 自启动/耗电管理/最近任务锁没有公开查询接口，一律标"需手动确认"，不假装检测；
 * - 不通过任何特权通道写入设置来伪造"已通过"。
 */
class KeepAliveGuideActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LTTGKDTheme {
                KeepAliveGuideScreen(
                    context = this,
                    onFinish = {
                        // 关闭时落盘标记：自动引导只发生一次，之后从设置页手动进入
                        App.get().appScope.launch { App.get().settings.setKeepAliveGuideDone(true) }
                        finish()
                    }
                )
            }
        }
    }
}

/** 单项状态：OK=真实通过；WARN=未通过；MANUAL=无接口需人工确认。 */
private enum class GuideStatus { OK, WARN, MANUAL }

/** 体检项：标题 + 状态说明 + 可选的一键入口。 */
private data class GuideItem(
    val title: String,
    val detail: String,
    val status: GuideStatus,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
    val optional: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KeepAliveGuideScreen(
    context: Context,
    onFinish: () -> Unit,
    autoRefresh: Boolean = true // 测试可关闭 ON_RESUME 刷新
) {
    var items by remember { mutableStateOf(buildItems(context)) }
    var showUninstallPrompt by remember { mutableStateOf(false) } // 结束时是否询问卸载 Shizuku
    val shizukuInstalled = remember { isPackageInstalled(context, SHIZUKU_PACKAGE) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // 从系统设置页返回后立即复检，避免用户看到过期状态
    DisposableEffect(lifecycleOwner, autoRefresh) {
        if (!autoRefresh) return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                items = buildItems(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val required = items.filter { !it.optional && it.status != GuideStatus.MANUAL }
    val passed = required.count { it.status == GuideStatus.OK }
    val manualCount = items.count { it.status == GuideStatus.MANUAL && !it.optional }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("保活体检") },
                navigationIcon = {
                    IconButton(onClick = onFinish) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "核心项 $passed/${required.size} 已通过" + if (manualCount > 0) " · 另有 $manualCount 项需手动确认" else "",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (passed == required.size) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.error
            )
            Text(
                "每一项都可以直接跳到对应系统页面。vivo 开启无障碍后会弹「允许 / 卸载 / 禁止」，必须点「允许」；直接返回会被系统判为拒绝。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            items.forEach { item -> GuideRow(item) }

            Spacer(Modifier.size(4.dp))
            if (shizukuInstalled) { // 用户主动要求：引导最后提示可手动卸载 Shizuku
                Card(Modifier.fillMaxWidth()) {
                    Text(
                        "Shizuku 是可选的：它只用于一次性授予权限。现在可以手动卸载，" +
                            "已授予小狐的权限会保留，不影响自动修复。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
            // 完成时若装了 Shizuku，先询问是否卸载，再关闭页面
            val finishOrPrompt = {
                if (shizukuInstalled) showUninstallPrompt = true else onFinish()
            }
            Button(onClick = finishOrPrompt, modifier = Modifier.fillMaxWidth()) {
                Text("完成")
            }
            OutlinedButton(onClick = finishOrPrompt, modifier = Modifier.fillMaxWidth()) {
                Text("稍后再说")
            }
        }
    }

    if (showUninstallPrompt) { // 卸载确认：说明"权限保留"，去卸载走系统卸载页
        AlertDialog(
            onDismissRequest = { showUninstallPrompt = false },
            title = { Text("可以卸载 Shizuku 了") },
            text = {
                Text(
                    "小狐已经获得所需的特权（WRITE_SECURE_SETTINGS），卸载 Shizuku 不会撤销。\n\n" +
                        "卸载后仅失去「用系统命令强制解冻通知监听」和「重装小狐时免电脑授权」两项能力；" +
                        "需要时再装回即可。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    openUninstall(context, SHIZUKU_PACKAGE)
                    showUninstallPrompt = false
                    onFinish()
                }) { Text("去卸载") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showUninstallPrompt = false
                    onFinish()
                }) { Text("保留") }
            }
        )
    }
}

/** 单行体检项：状态图标 + 标题/说明 + 右侧动作按钮。 */
@Composable
private fun GuideRow(item: GuideItem) {
    val (icon, tint) = when (item.status) {
        GuideStatus.OK -> Icons.Filled.CheckCircle to MaterialTheme.colorScheme.primary
        GuideStatus.WARN -> Icons.Filled.Warning to MaterialTheme.colorScheme.error
        GuideStatus.MANUAL -> Icons.Filled.Info to MaterialTheme.colorScheme.outline
    }
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(icon, contentDescription = null, tint = tint)
            Column(Modifier.weight(1f)) {
                Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(item.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item.action?.let { act ->
                OutlinedButton(onClick = act) { Text(item.actionLabel ?: "去开启", fontSize = 12.sp) }
            }
        }
    }
}

/** 组装全部体检项（每次调用实时取状态，不做缓存）。 */
private fun buildItems(context: Context): List<GuideItem> {
    val a11yEnabled = a11yEnabledInSettings(context)
    val a11yConnected = SkipAccessibilityService.instance != null
    val listenerEnabled = NotificationManagerCompat.getEnabledListenerPackages(context)
        .contains(context.packageName)
    val listenerConnected = FoxNotificationListener.instance != null
    val batteryExempt = context.getSystemService(PowerManager::class.java)
        ?.isIgnoringBatteryOptimizations(context.packageName) == true
    val notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
    val shizuku = A11yFixer.isShizukuAvailable()

    return listOf(
        GuideItem(
            title = "无障碍服务",
            detail = when {
                a11yConnected -> "已连接，广告跳过正常"
                a11yEnabled -> "已启用，正在等待系统连接（约 10 秒）"
                else -> "未开启，广告跳过无法工作"
            },
            status = if (a11yConnected) GuideStatus.OK else GuideStatus.WARN,
            actionLabel = "去开启",
            action = { openA11ySettings(context) }
        ),
        GuideItem(
            title = "通知使用权",
            detail = when {
                listenerEnabled && listenerConnected -> "已授权并运行，可自动过滤营销推送"
                listenerEnabled -> "已授权，但监听服务未运行（可一键重绑）"
                else -> "未授权，通知过滤不可用"
            },
            status = if (listenerEnabled && listenerConnected) GuideStatus.OK else GuideStatus.WARN,
            actionLabel = "去设置",
            action = { openActivity(context, ListenerHealthActivity::class.java) }
        ),
        GuideItem(
            title = "电池优化豁免",
            detail = if (batteryExempt) "已加入白名单" else "未加入白名单，后台可能被系统限制",
            status = if (batteryExempt) GuideStatus.OK else GuideStatus.WARN,
            actionLabel = "去设置",
            action = { requestIgnoreBatteryOptimizations(context) }
        ),
        GuideItem(
            title = "通知权限",
            detail = if (notificationsEnabled) "已允许" else "已关闭，掉线提醒与跳过提示无法送达",
            status = if (notificationsEnabled) GuideStatus.OK else GuideStatus.WARN,
            actionLabel = "去设置",
            action = { openAppNotificationSettings(context) }
        ),
        GuideItem(
            title = "自启动",
            detail = "系统不提供查询接口，请在系统设置中允许小狐自启动",
            status = GuideStatus.MANUAL,
            actionLabel = "去设置",
            action = {
                if (!OemSettingsIntents.openAutoStart(context)) {
                    OemSettingsIntents.openAppDetails(context)
                    Toast.makeText(context, "未找到自启动页，请在应用详情中查找", Toast.LENGTH_LONG).show()
                }
            }
        ),
        GuideItem(
            title = "耗电管理",
            detail = "请在系统设置中把耗电策略设为「不限制」",
            status = GuideStatus.MANUAL,
            actionLabel = "应用详情",
            action = { OemSettingsIntents.openAppDetails(context) }
        ),
        GuideItem(
            title = "最近任务锁",
            detail = "在最近任务界面下拉小狐卡片（或长按）加锁，防止一键清理",
            status = GuideStatus.MANUAL
        ),
        GuideItem(
            title = "Shizuku 特权通道（可选）",
            detail = if (shizuku) "可用（免 adb 自动修复监听/无障碍）"
            else "未启用；不装也能用，装上可免 adb 自愈",
            status = if (shizuku) GuideStatus.OK else GuideStatus.MANUAL,
            optional = true,
            actionLabel = "去授权",
            action = { openActivity(context, ListenerHealthActivity::class.java) }
        )
    )
}

/** 系统视角的无障碍启用状态（不含服务实例检查，实例由调用方单独判断）。 */
private fun a11yEnabledInSettings(context: Context): Boolean {
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ) ?: ""
    if (enabled.contains("${context.packageName}/")) return true
    // 兜底：部分 ROM 列表字符串滞后，直接问 AccessibilityManager
    val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE)
        as? android.view.accessibility.AccessibilityManager
    val list = am?.getEnabledAccessibilityServiceList(
        android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
    ) ?: return false
    return list.any { it.resolveInfo.serviceInfo.packageName == context.packageName }
}

/** 打开系统无障碍设置（必须点"允许"的提示与主页保持一致）。 */
private fun openA11ySettings(context: Context) {
    Toast.makeText(context, "请在列表中点开小狐，并选择「允许」", Toast.LENGTH_LONG).show()
    val ok = runCatching {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (!ok) Toast.makeText(context, "当前系统无法打开无障碍设置", Toast.LENGTH_LONG).show()
}

/** 拉起系统电池优化豁免确认框；机型不支持时退回设置列表。 */
private fun requestIgnoreBatteryOptimizations(context: Context) {
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        .setData(Uri.parse("package:${context.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(direct) }.isFailure) {
        val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(fallback) }.isFailure) {
            Toast.makeText(context, "请在系统设置中手动关闭电池优化", Toast.LENGTH_LONG).show()
        }
    }
}

/** 打开本应用的通知设置（Android 8+ 走包名直达）。 */
private fun openAppNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(intent) }.isFailure) {
        OemSettingsIntents.openAppDetails(context)
    }
}

/** 打开内部 Activity（失败给出提示，避免"点了没反应"）。 */
private fun openActivity(context: Context, target: Class<out Activity>) {
    val ok = runCatching {
        context.startActivity(Intent(context, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (!ok) Toast.makeText(context, "页面打开失败", Toast.LENGTH_SHORT).show()
}

/** Shizuku 官方包名（社区分支沿用同一 appId）。 */
private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

/** 是否安装了指定包（用于判断是否需要提示卸载 Shizuku）。 */
private fun isPackageInstalled(context: Context, pkg: String): Boolean = runCatching {
    context.packageManager.getPackageInfo(pkg, 0)
}.isSuccess

/** 拉起系统卸载确认页；失败退回应用详情页（用户可继续点卸载）。 */
private fun openUninstall(context: Context, pkg: String) {
    val direct = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(direct) }.isFailure) {
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(details) }.isFailure) {
            Toast.makeText(context, "无法打开卸载页，请到系统设置中卸载", Toast.LENGTH_LONG).show()
        }
    }
}
