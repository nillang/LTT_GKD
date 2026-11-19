package com.ltt.gkd.ui.health

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ltt.gkd.notification.health.DeviceLimitChecker
import com.ltt.gkd.notification.health.LimitCheck
import com.ltt.gkd.notification.health.LimitStatus
import com.ltt.gkd.notification.health.ListenerHealthCoordinator
import com.ltt.gkd.notification.health.ListenerHealthSnapshot
import com.ltt.gkd.notification.health.ListenerHealthStore
import com.ltt.gkd.notification.health.ListenerFixer
import com.ltt.gkd.notification.service.FoxNotificationListener
import com.ltt.gkd.service.A11yFixer
import com.ltt.gkd.service.ShizukuController
import com.ltt.gkd.ui.theme.LTTGKDTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ListenerHealthActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LTTGKDTheme {
                ListenerHealthScreen(
                    context = this,
                    onOpenSettings = {
                        // 直达详情页失败时退回通知使用权列表，并给出提示：避免"点了没反应"的观感
                        val detail = com.ltt.gkd.notification.health.ListenerSettingsIntent.create(this)
                        val ok = runCatching { startActivity(detail) }.isSuccess
                        if (!ok) {
                            val fallback = runCatching {
                                startActivity(
                                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                            if (fallback.isFailure) {
                                Toast.makeText(this, "当前系统无法打开通知使用权设置", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class) // TopAppBar 属实验性 API，与其它页面一致
@Composable
internal fun ListenerHealthScreen(
    context: Context, // 只依赖 Context，便于 Compose 测试直接渲染
    onOpenSettings: () -> Unit,
    autoRefresh: Boolean = true // 测试可关闭 2 秒轮询，避免无限循环拖住测试时钟
) {
    val store = remember { ListenerHealthStore.of(context) }
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf(store.snapshot()) }
    var enabled by remember {
        mutableStateOf(
            androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context)
                .contains(context.packageName)
        )
    }
    var instancePresent by remember { mutableStateOf(FoxNotificationListener.instance != null) }
    var checks by remember { mutableStateOf(DeviceLimitChecker.check(context)) }
    // Shizuku 状态（§5.64，对齐 GKD 用法）：服务在运行 / 已授权
    var shizukuAlive by remember { mutableStateOf(ShizukuController.isBinderAlive()) }
    var shizukuGranted by remember { mutableStateOf(ShizukuController.hasPermission()) }

    // 授权回调：拿到权限立即执行一次性 pm grant，把 Shizuku 通道转成 App 内直写
    val permissionListener = remember {
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == ShizukuController.REQUEST_CODE) { // 只处理本页发起的请求
                shizukuGranted = grantResult == PackageManager.PERMISSION_GRANTED
                if (shizukuGranted) {
                    scope.launch {
                        A11yFixer.grantSelf(context) // 授予 WRITE_SECURE_SETTINGS
                        checks = DeviceLimitChecker.check(context) // 刷新自检结果
                        Toast.makeText(context, "Shizuku 已授权，后续可免 adb 自愈", Toast.LENGTH_LONG).show()
                    }
                } else {
                    Toast.makeText(context, "Shizuku 授权被拒绝", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    DisposableEffect(Unit) {
        ShizukuController.addPermissionResultListener(permissionListener)
        onDispose { ShizukuController.removePermissionResultListener(permissionListener) }
    }

    // 已授权但 WRITE_SECURE_SETTINGS 仍缺失（如换机后重装）：进页面即补一次 pm grant，
    // 无需用户再点授权按钮（此前只有授权回调路径会执行 grantSelf，已授权状态永远补不上）
    LaunchedEffect(autoRefresh) {
        if (!autoRefresh) return@LaunchedEffect
        if (shizukuGranted && !A11yFixer.hasSecureSettingsPermission(context)) {
            A11yFixer.grantSelf(context)
            checks = DeviceLimitChecker.check(context)
        }
    }

    LaunchedEffect(autoRefresh) {
        if (!autoRefresh) return@LaunchedEffect // 测试模式：不启动轮询
        while (true) {
            snapshot = store.snapshot()
            enabled = androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context)
                .contains(context.packageName)
            instancePresent = FoxNotificationListener.instance != null
            shizukuAlive = ShizukuController.isBinderAlive() // 用户可能刚启动 Shizuku
            shizukuGranted = ShizukuController.hasPermission()
            delay(2_000L)
        }
    }

    Scaffold(
        topBar = { // 与首页/日志页一致的顶部栏：负责状态栏 inset，并提供返回入口
            TopAppBar(
                title = { Text(context.getString(com.ltt.gkd.R.string.listener_health_title)) },
                navigationIcon = {
                    IconButton(onClick = { (context as? Activity)?.finish() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { inner -> // 内容区（inner 已含顶部栏与系统栏安全区）
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val statusText = when {
                !enabled -> context.getString(com.ltt.gkd.R.string.listener_health_status_disabled)
                instancePresent -> context.getString(com.ltt.gkd.R.string.listener_health_status_on)
                else -> context.getString(com.ltt.gkd.R.string.listener_health_status_off)
            }
            Text(
                statusText,
                fontSize = 18.sp,
                color = if (enabled && instancePresent) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.error
            )

        Card {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(context.getString(
                    com.ltt.gkd.R.string.listener_health_last_connected,
                    formatTime(snapshot.lastConnectedAt)
                ), fontSize = 13.sp)
                Text(context.getString(
                    com.ltt.gkd.R.string.listener_health_disconnect_count,
                    snapshot.disconnectCount
                ), fontSize = 13.sp)
                Text(context.getString(
                    com.ltt.gkd.R.string.listener_health_last_reason,
                    snapshot.lastReason.ifEmpty { "-" }
                ), fontSize = 13.sp)
                Text(context.getString(
                    com.ltt.gkd.R.string.listener_health_attempts,
                    snapshot.rebindAttempts,
                    snapshot.lastRebindResult.ifEmpty { "-" }
                ), fontSize = 13.sp)
                Text(context.getString(
                    com.ltt.gkd.R.string.listener_health_last_delivery,
                    formatTime(snapshot.lastDeliveryAt)
                ), fontSize = 13.sp)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = {
                scope.launch {
                    // 有特权通道时先用系统命令强制重绑：vivo 上 requestRebind 已被证伪
                    // （5563 次全失败），而 cmd notification disallow/allow_listener 实测有效
                    val privileged = if (ListenerFixer.canFix(context)) {
                        ListenerFixer.forceFix(context, "health_page")
                    } else {
                        null
                    }
                    val requested = ListenerHealthCoordinator.requestRebindNow(context, "health_page")
                    snapshot = store.snapshot() // 立即刷新，不等 2 秒轮询，避免"点了没反应"的观感
                    Toast.makeText(
                        context,
                        when {
                            privileged == true -> "已通过 Shizuku 强制重绑，4 秒后自动复查"
                            requested -> "已请求系统重绑，4 秒后自动复查"
                            else -> "重绑请求失败，请用下方按钮打开系统设置"
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                    delay(4_000L)
                    val healthy = ListenerHealthCoordinator.check(context, "health_page_verify")
                    snapshot = store.snapshot()
                    Toast.makeText(
                        context,
                        if (healthy) "复查完成：监听正常" else "复查完成：监听仍未连接",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }) { Text(context.getString(com.ltt.gkd.R.string.listener_health_rebind)) }

            Button(onClick = {
                scope.launch {
                    val healthy = ListenerHealthCoordinator.check(context, "health_page_manual")
                    snapshot = store.snapshot()
                    checks = DeviceLimitChecker.check(context)
                    Toast.makeText(
                        context,
                        if (healthy) "检测完成：监听正常" else "检测完成：监听未连接，可「立即重绑」或去系统设置开启",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }) { Text(context.getString(com.ltt.gkd.R.string.listener_health_recheck)) }
        }
        Button(
            onClick = { // 先说明会打开系统页，避免点了以为没反应
                Toast.makeText(
                    context,
                    "即将打开系统通知使用权设置，请在列表里手动授权小狐",
                    Toast.LENGTH_LONG
                ).show()
                onOpenSettings()
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(context.getString(com.ltt.gkd.R.string.listener_health_settings))
        }

        Text(
            context.getString(com.ltt.gkd.R.string.listener_health_self_check),
            fontSize = 16.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
        )
        checks.forEach { check -> LimitRow(check) }
        // Shizuku 已运行但未授权：给出一键授权入口（与 GKD 的交互一致，由用户点击触发）
        if (shizukuAlive && !shizukuGranted) {
            Button(
                onClick = {
                    if (!ShizukuController.requestPermission()) {
                        Toast.makeText(
                            context,
                            "未检测到 Shizuku 服务，请先安装并启动 Shizuku",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("授权 Shizuku（免 adb 自愈）")
            }
            Text(
                "授权后小狐会执行一次 pm grant，此后即使 Shizuku 未常驻、没有电脑，也能自动修复无障碍与通知监听。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (DeviceLimitChecker.isAggressiveOem()) { // §5.64：把"需手动确认"变成一键直达
            Button(
                onClick = {
                    val ok = com.ltt.gkd.util.OemSettingsIntents.openAutoStart(context)
                    if (!ok) {
                        Toast.makeText(
                            context,
                            "未找到自启动设置页，请在系统设置中手动允许小狐自启动",
                            Toast.LENGTH_LONG
                        ).show()
                        com.ltt.gkd.util.OemSettingsIntents.openAppDetails(context) // 退回应用详情
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("打开自启动设置（防止被系统清理）")
            }
            Text(
                "提示：vivo 还需在「耗电管理」中把小狐设为“不限制”。仅在最近任务里锁定不够——" +
                    "系统清理器（com.bbk.theme 等）仍可强制停止应用，停止后任何自愈代码都无法运行。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun LimitRow(check: LimitCheck) {
    val statusText = when (check.status) {
        LimitStatus.OK -> "正常"
        LimitStatus.WARN -> "需处理"
        LimitStatus.UNKNOWN -> "需手动确认"
    }
    val color = when (check.status) {
        LimitStatus.OK -> MaterialTheme.colorScheme.primary
        LimitStatus.WARN -> MaterialTheme.colorScheme.error
        LimitStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(Modifier.fillMaxWidth()) {
        Text("${check.name}：$statusText", fontSize = 14.sp, color = color)
        Text(check.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun formatTime(value: Long): String {
    if (value <= 0L) return "从未"
    return SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(value))
}
