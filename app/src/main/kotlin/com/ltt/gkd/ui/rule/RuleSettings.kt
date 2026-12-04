package com.ltt.gkd.ui.rule

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.ui.components.FoxCard
import com.ltt.gkd.ui.components.FoxRow
import com.ltt.gkd.ui.components.FoxTrailing
import com.ltt.gkd.ui.settings.SettingsViewModel

// 规则页的订阅自动更新与分享设置（2026-12-04 UI 重构：自设置页迁入，订阅相关只在规则页出现一处）

/** 可选的自动更新间隔（小时）。 */
private val INTERVALS = listOf(6, 12, 24, 72)

/** 「订阅」分页顶部：自动更新开关 + 间隔。 */
@Composable
internal fun SubscriptionAutoUpdateCard(settings: SettingsStore) {
    val vm = remember(settings) { SettingsViewModel(settings) }
    DisposableEffect(vm) { onDispose { vm.close() } }
    val enabled by vm.subscriptionEnabled.collectAsState(initial = false)
    val interval by vm.subscriptionIntervalHours.collectAsState(initial = 24)
    FoxCard(
        title = "自动更新",
        icon = Icons.Filled.Sync,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp)
    ) {
        FoxRow(
            title = "后台同步订阅规则",
            subtitle = if (enabled) "每 $interval 小时同步一次所有启用的订阅源" else "已关闭，可在下方手动同步",
            icon = Icons.Filled.Schedule,
            trailing = FoxTrailing.Toggle(enabled) { vm.setSubscriptionEnabled(it) }
        )
        if (enabled) {
            Row(
                Modifier.fillMaxWidth().padding(start = 56.dp, end = 16.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                INTERVALS.forEach { h ->
                    FilterChip(
                        selected = interval == h,
                        onClick = { vm.saveSubscriptionInterval(h.toString()) },
                        label = { Text("${h}h", fontSize = 12.sp) }
                    )
                }
            }
        }
    }
}

/** 规则页菜单「分享设置」：上传规则到 Gist 所需的设备 ID、GitHub Token、Gist ID。 */
@Composable
internal fun ShareSettingsDialog(settings: SettingsStore, onDismiss: () -> Unit) {
    val vm = remember(settings) { SettingsViewModel(settings) }
    DisposableEffect(vm) { onDispose { vm.close() } }
    val deviceId by vm.deviceId.collectAsState(initial = "")
    // 输入框用本地状态，避免 Flow 异步回写导致光标跳动
    var token by remember { mutableStateOf("") }
    var gistId by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { vm.githubToken.collect { token = it } }
    LaunchedEffect(Unit) { vm.gistId.collect { gistId = it } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("分享设置") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("把本地规则上传到自己的 GitHub Gist，分享给他人订阅。", fontSize = 13.sp)
                Column {
                    Text("设备 ID", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SelectionContainer { Text(deviceId.ifEmpty { "上传规则时自动生成" }, fontSize = 14.sp) }
                }
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it; vm.saveGithubToken(it) },
                    label = { Text("GitHub Token") },
                    placeholder = { Text("ghp_xxxxxxxx") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = gistId,
                    onValueChange = { gistId = it; vm.saveGistId(it) },
                    label = { Text("Gist ID（首次上传后自动填入）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Token 用 Android Keystore 加密后只存在本机；Gist 设为私有。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } }
    )
}
