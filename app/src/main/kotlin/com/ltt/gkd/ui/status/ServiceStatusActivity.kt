package com.ltt.gkd.ui.status

import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ltt.gkd.App
import com.ltt.gkd.service.A11yFixer
import com.ltt.gkd.service.KeepAliveProfiles
import com.ltt.gkd.service.ShizukuController
import com.ltt.gkd.ui.components.FoxCard
import com.ltt.gkd.ui.components.FoxDivider
import com.ltt.gkd.ui.components.FoxNote
import com.ltt.gkd.ui.components.FoxRow
import com.ltt.gkd.ui.components.FoxSpacing
import com.ltt.gkd.ui.components.FoxStatusOrb
import com.ltt.gkd.ui.components.FoxTrailing
import com.ltt.gkd.ui.settings.SettingsViewModel
import com.ltt.gkd.ui.theme.LTTGKDTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

/**
 * 服务状态页（2026-12-04 UI 重构）：合并原「保活体检」（KeepAliveGuideActivity）与「服务健康」（ListenerHealthActivity）。
 *
 * 连接（无障碍、通知监听）→ 权限检查（逐项一键直达）→ 保活（常驻开关 + 品牌指引）。
 * 首次启动自动进入一次；冻结提醒、监听告警通知也指向本页。
 */
class ServiceStatusActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LTTGKDTheme {
                ServiceStatusScreen(context = this, onBack = {
                    App.get().appScope.launch { App.get().settings.setKeepAliveGuideDone(true) }
                    finish()
                })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ServiceStatusScreen(context: Context, onBack: () -> Unit, autoRefresh: Boolean = true) {
    val settings = App.get().settings
    val vm = remember(settings) { SettingsViewModel(settings) }
    DisposableEffect(vm) { onDispose { vm.close() } }
    val confirmedSet by settings.keepAliveManualConfirmed.collectAsState(initial = emptySet())
    val keepAliveAlways by settings.keepAliveAlways.collectAsState(initial = true)
    var items by remember { mutableStateOf(ServiceChecks.build(context, emptySet())) }
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    // 从系统设置页返回立即复检；停留期间每秒刷新（vivo 绑定约 5~8 秒，用户盯着页面时也要能变绿）
    DisposableEffect(lifecycleOwner, confirmedSet) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) items = ServiceChecks.build(context, confirmedSet)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(autoRefresh, confirmedSet) {
        items = ServiceChecks.build(context, confirmedSet)
        while (autoRefresh) {
            delay(1_000L)
            items = ServiceChecks.build(context, confirmedSet)
        }
    }
    // Shizuku 授权回调：拿到权限立即一次性 pm grant，此后不再依赖 Shizuku
    val shizukuListener = remember {
        Shizuku.OnRequestPermissionResultListener { requestCode, result ->
            if (requestCode != ShizukuController.REQUEST_CODE) return@OnRequestPermissionResultListener
            if (result == PackageManager.PERMISSION_GRANTED) {
                scope.launch {
                    A11yFixer.grantSelf(context)
                    Toast.makeText(context, "已获得自动恢复所需权限", Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(context, "Shizuku 授权被拒绝", Toast.LENGTH_SHORT).show()
            }
        }
    }
    DisposableEffect(Unit) {
        ShizukuController.addPermissionResultListener(shizukuListener)
        onDispose { ShizukuController.removePermissionResultListener(shizukuListener) }
    }

    val pending = ServiceChecks.pendingCount(items)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("服务状态") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = FoxSpacing
        ) {
            // ---- 总览 ----
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                FoxStatusOrb(ok = pending == 0, pending = pending)
                Spacer(Modifier.width(18.dp))
                Column {
                    Text(
                        if (pending == 0) "一切正常" else "$pending 项需要处理",
                        fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "进入银行、支付、系统设置时系统会临时停用小狐，离开后约 1 秒自动恢复，不是故障",
                        fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // ---- 连接 ----
            FoxCard(title = "连接", icon = Icons.Filled.Sensors) {
                val list = items.filter { it.group == CheckGroup.CONNECTION }
                list.forEachIndexed { i, item ->
                    if (i > 0) FoxDivider()
                    CheckRow(item, context) { key, v -> scope.launch { settings.setKeepAliveManualConfirmed(key, v) } }
                }
            }

            // ---- 权限检查 ----
            FoxCard(title = "权限检查", icon = Icons.Filled.VerifiedUser) {
                val list = items.filter { it.group == CheckGroup.PERMISSION }
                list.forEachIndexed { i, item ->
                    if (i > 0) FoxDivider()
                    CheckRow(item, context) { key, v -> scope.launch { settings.setKeepAliveManualConfirmed(key, v) } }
                }
            }

            // ---- 保活 ----
            val profile = remember { KeepAliveProfiles.current() }
            FoxCard(title = "保活", icon = Icons.Filled.Shield) {
                FoxRow(
                    title = "常驻保活",
                    subtitle = "通知栏保留一条静默通知，降低被清理的概率",
                    icon = Icons.Filled.PowerSettingsNew,
                    trailing = FoxTrailing.Toggle(keepAliveAlways) { on -> vm.setKeepAliveAlways(on) } // 保存并拉起/停止保活服务
                )
                profile.tips.filter { it.isNotBlank() }.forEach { tip ->
                    FoxDivider()
                    FoxRow(
                        title = "${profile.brandName} 建议", subtitle = tip, icon = Icons.Filled.Lightbulb,
                        iconTint = MaterialTheme.colorScheme.primary, trailing = FoxTrailing.Value("")
                    )
                }
            }
            FoxNote("vivo 开启无障碍后会弹出「允许 / 卸载 / 禁止」，请选「允许」；直接返回会被系统当作拒绝。")
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** 单项检查：统一设置行 + （无查询接口的项）「我已设置」勾选。 */
@Composable
private fun CheckRow(item: ServiceCheck, context: Context, onManual: (String, Boolean) -> Unit) {
    val action = item.action
    FoxRow(
        title = item.title,
        subtitle = item.detail,
        icon = iconFor(item.key),
        iconTint = MaterialTheme.colorScheme.primary,
        status = item.status,
        trailing = if (action != null && item.actionLabel != null) FoxTrailing.Action(item.actionLabel) { action(context) }
        else FoxTrailing.Value(if (item.optional) "可选" else "")
    )
    val key = item.manualKey
    if (key != null) {
        Row(Modifier.padding(start = 44.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = item.confirmed, onCheckedChange = { onManual(key, it) })
            Text(
                if (item.confirmed) "已确认设置" else "我已设置",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun iconFor(key: String): ImageVector = when (key) {
    "a11y" -> Icons.Filled.AccessibilityNew
    "listener" -> Icons.Filled.NotificationsActive
    "post_notifications" -> Icons.Filled.Notifications
    "battery" -> Icons.Filled.BatteryChargingFull
    "autostart" -> Icons.Filled.RocketLaunch
    "recents" -> Icons.Filled.Lock
    "usage" -> Icons.Filled.BarChart
    "shizuku" -> Icons.Filled.Terminal
    else -> Icons.Filled.AdminPanelSettings
}
