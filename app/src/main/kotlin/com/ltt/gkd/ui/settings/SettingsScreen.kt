package com.ltt.gkd.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ltt.gkd.BuildConfig
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.ui.components.FoxCard
import com.ltt.gkd.ui.components.FoxDivider
import com.ltt.gkd.ui.components.FoxPageTitle
import com.ltt.gkd.ui.components.FoxRow
import com.ltt.gkd.ui.components.FoxSpacing
import com.ltt.gkd.ui.components.FoxStatusOrb
import com.ltt.gkd.ui.components.FoxTrailing
import com.ltt.gkd.ui.status.ServiceChecks
import kotlinx.coroutines.delay

/**
 * 设置页（2026-12-04 UI 重构，方案-设置页与UI重构）：服务状态卡 + 跳过广告 + 通知拦截 + 其他。
 *
 * 同一功能全 App 只出现一处：无障碍开关在首页，权限与保活在服务状态页，
 * 订阅自动更新在「规则 → 订阅」，GitHub 分享设置在规则页菜单，详细日志在日志页。
 */
@Composable
fun SettingsScreen(
    settings: SettingsStore,
    onOpenStatus: () -> Unit,
    onOpenWhitelist: () -> Unit,
    onOpenLaunchHistory: () -> Unit,
    notifGranted: Boolean,
    onOpenNotifPermission: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenLogs: () -> Unit
) {
    val vm = remember(settings) { SettingsViewModel(settings) }
    DisposableEffect(vm) { onDispose { vm.close() } }
    val ctx = LocalContext.current
    val skipNoti by vm.skipNotificationEnabled.collectAsState(initial = false)
    val notiMgr by vm.notificationEnabled.collectAsState(initial = false)
    val confirmed by settings.keepAliveManualConfirmed.collectAsState(initial = emptySet())

    // 状态卡：与服务状态页同一套检查，回到页面即刷新，停留期间 2 秒刷新一次
    var pending by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, confirmed) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) pending = ServiceChecks.pendingCount(ServiceChecks.build(ctx, confirmed))
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(confirmed) {
        while (true) {
            pending = ServiceChecks.pendingCount(ServiceChecks.build(ctx, confirmed))
            delay(2_000L)
        }
    }
    var showBuild by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = FoxSpacing
    ) {
        FoxPageTitle("设置")

        StatusSummaryCard(pending = pending, onClick = onOpenStatus)

        FoxCard(title = "跳过广告", icon = Icons.Filled.SkipNext) {
            FoxRow(
                title = "应用白名单", subtitle = "这些应用不执行跳过",
                icon = Icons.Filled.Block, onClick = onOpenWhitelist
            )
            FoxDivider()
            FoxRow(
                title = "应用打开记录", subtitle = "每次打开是否有广告、是否已跳过",
                icon = Icons.Filled.History, onClick = onOpenLaunchHistory
            )
            FoxDivider()
            FoxRow(
                title = "跳过时通知提示", subtitle = "成功跳过后在通知栏提示一下",
                icon = Icons.Filled.Notifications,
                trailing = FoxTrailing.Toggle(skipNoti) { vm.setSkipNotificationEnabled(it) }
            )
        }

        FoxCard(title = "通知拦截", icon = Icons.Filled.NotificationsOff, accent = MaterialTheme.colorScheme.secondary) {
            if (notifGranted) {
                FoxRow(
                    title = "启用拦截", subtitle = if (notiMgr) "正在静默营销推送" else "已关闭",
                    icon = Icons.Filled.NotificationsOff,
                    trailing = FoxTrailing.Toggle(notiMgr) { on ->
                        vm.setNotificationManagerEnabled(on)
                        // 关闭时立即撤销常驻告警与闹钟，避免"关了没用"的观感
                        if (!on) com.ltt.gkd.notification.health.ListenerHealthCoordinator.onFeatureDisabled(ctx.applicationContext)
                    }
                )
            } else {
                FoxRow(
                    title = "启用拦截", subtitle = "需要先授权通知使用权",
                    icon = Icons.Filled.NotificationsOff,
                    trailing = FoxTrailing.Action("去授权", onOpenNotifPermission),
                    onClick = onOpenNotifPermission
                )
            }
            FoxDivider()
            FoxRow(
                title = "拦截模式与规则", subtitle = "智能 / 标准 / 严格，以及自定义规则",
                icon = Icons.Filled.Tune, onClick = onOpenNotifications
            )
        }

        FoxCard(title = "其他", icon = Icons.Filled.MoreHoriz, accent = MaterialTheme.colorScheme.outline) {
            FoxRow(
                title = "日志", subtitle = "运行日志、诊断包导出",
                icon = Icons.AutoMirrored.Filled.Article, onClick = onOpenLogs
            )
            FoxDivider()
            FoxRow(
                title = "关于小狐",
                subtitle = if (showBuild) {
                    "构建 ${BuildConfig.BUILD_DATE} · seq ${BuildConfig.BUILD_SEQ} · 源码 ${BuildConfig.BUILD_SOURCE_HASH}" +
                        if (BuildConfig.BUILD_GIT_DIRTY) " · 未提交改动" else ""
                } else null,
                icon = Icons.Filled.Info,
                trailing = FoxTrailing.Value("v${BuildConfig.VERSION_NAME}"),
                onClick = { showBuild = !showBuild }
            )
        }
    }
}

/**
 * 服务状态卡：首页电源圆的延续——正常时主色实底白字，需处理时浅琥珀底，一眼可见。
 */
@Composable
private fun StatusSummaryCard(pending: Int, onClick: () -> Unit) {
    val ok = pending == 0
    val scheme = MaterialTheme.colorScheme
    val bg = if (ok) scheme.primary else Color(0xFFFFF1DC)
    val fg = if (ok) scheme.onPrimary else Color(0xFF6B4100)
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = bg,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            if (ok) {
                // 实底卡片上用白色圆点，避免同色叠加看不清
                Surface(shape = CircleShape, color = Color.White.copy(alpha = 0.18f)) {
                    Icon(
                        Icons.Filled.Check, contentDescription = null, tint = Color.White,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            } else {
                FoxStatusOrb(ok = false, pending = pending, size = 44.dp)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (ok) "服务运行正常" else "$pending 项需要处理",
                    fontSize = 17.sp, fontWeight = FontWeight.Bold, color = fg
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    if (ok) "无障碍、通知监听与保活设置都已就绪" else "点此查看连接、权限与保活设置",
                    fontSize = 12.sp, color = fg.copy(alpha = 0.8f)
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "查看", tint = fg)
        }
    }
}
