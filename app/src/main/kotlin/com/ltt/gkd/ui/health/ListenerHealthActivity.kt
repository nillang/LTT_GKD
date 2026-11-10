package com.ltt.gkd.ui.health

import android.app.Activity
import android.content.Context
import android.content.Intent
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
import com.ltt.gkd.notification.service.FoxNotificationListener
import com.ltt.gkd.ui.theme.LTTGKDTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

    LaunchedEffect(autoRefresh) {
        if (!autoRefresh) return@LaunchedEffect // 测试模式：不启动轮询
        while (true) {
            snapshot = store.snapshot()
            enabled = androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context)
                .contains(context.packageName)
            instancePresent = FoxNotificationListener.instance != null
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
                    val requested = ListenerHealthCoordinator.requestRebindNow(context, "health_page")
                    snapshot = store.snapshot() // 立即刷新，不等 2 秒轮询，避免"点了没反应"的观感
                    Toast.makeText(
                        context,
                        if (requested) "已请求系统重绑，4 秒后自动复查"
                        else "重绑请求失败，请用下方按钮打开系统设置",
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
