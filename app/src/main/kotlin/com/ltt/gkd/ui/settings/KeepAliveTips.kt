package com.ltt.gkd.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import com.ltt.gkd.ui.theme.WarningContainer
import com.ltt.gkd.ui.theme.OnWarningContainer
import androidx.compose.foundation.isSystemInDarkTheme
import com.ltt.gkd.util.Logger

// 设置页保活与权限引导（2026-12-04 自 SettingsScreen.kt 拆出，行为不变）

/** 服务未运行时的醒目保活引导横幅：粉桃色警告样式，引导用户开启并做保活设置。 */
@Composable // 标记为 Composable
internal fun KeepAliveBanner(onClick: () -> Unit) { // 保活引导横幅
    val dark = isSystemInDarkTheme() // 深色模式判断
    Surface( // 横幅容器
        color = if (dark) Color(0xFF5D1F10) else WarningContainer, // 粉桃色背景（深色模式适配）
        shape = RoundedCornerShape(16.dp), // 大圆角更柔和
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick) // 占满 + 整体可点击
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { // 内容列
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { // 标题行
                Icon( // 信息图标
                    Icons.Filled.Info, // 图标
                    contentDescription = null, // 无障碍描述
                    tint = if (dark) Color(0xFFFFB59D) else OnWarningContainer, // 前景色（深色适配）
                    modifier = Modifier.size(20.dp) // 尺寸
                )
                Text(
                    "广告跳过服务未运行",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (dark) Color(0xFFFFB59D) else OnWarningContainer // 前景色（深色适配）
                )
            }
            Text( // 说明
                "服务可能被系统回收。建议：最近任务给小狐加锁、允许后台活动与自启动。点击前往开启。",
                fontSize = 13.sp,
                color = if (dark) Color(0xFFFFD6CC) else OnWarningContainer, // 前景色（深色适配）
                lineHeight = 18.sp // 行高
            )
        }
    }
}

/**
 * 通知访问权限未授权时的醒目引导横幅（§10.3）：粉桃色警告样式，与 KeepAliveBanner 同款 v5 设计语言。
 *
 * 文案强调两点：① 通知管理是新核心功能（营销推送过滤）；② 授权入口在系统"通知使用权"页。
 * 点击整体跳转系统设置；授权返回后 ON_RESUME 刷新，横幅自动替换为总开关卡片。
 */
@Composable // 标记为 Composable
internal fun NotifPermissionBanner(onClick: () -> Unit) { // 通知权限引导横幅
    val dark = isSystemInDarkTheme() // 深色模式判断
    Surface( // 横幅容器
        color = if (dark) Color(0xFF5D1F10) else WarningContainer, // 粉桃色背景（深色模式适配，与 KeepAliveBanner 一致）
        shape = RoundedCornerShape(16.dp), // 大圆角
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick) // 占满 + 整体可点击
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { // 内容列
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { // 标题行
                Icon( // 信息图标
                    Icons.Filled.Notifications, // 通知图标
                    contentDescription = null, // 无障碍描述留空
                    tint = if (dark) Color(0xFFFFB59D) else OnWarningContainer, // 前景色（深色适配）
                    modifier = Modifier.size(20.dp) // 尺寸
                )
                Text(
                    "通知管理未开启",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (dark) Color(0xFFFFB59D) else OnWarningContainer // 前景色（深色适配）
                )
            }
            Text( // 说明
                "授权通知使用权后，可自动过滤营销推送并统计通知情况。" + // 功能价值
                        "所有内容仅本地处理，绝不上传。点击前往开启。", // 隐私承诺 + 行动引导
                fontSize = 13.sp,
                color = if (dark) Color(0xFFFFD6CC) else OnWarningContainer, // 前景色（深色适配）
                lineHeight = 18.sp // 行高
            )
        }
    }
}

/** 后台保活提示项：圆形序号徽章 + 提示文字。 */
@Composable // 标记为 Composable
internal fun KeepAliveTip(index: String, text: String) { // 保活提示项
    Row( // 横向布局
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box( // 序号徽章
            Modifier.size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape), // 圆形主色背景
            contentAlignment = Alignment.Center // 居中
        ) {
            Text( // 序号文字
                index, // 序号
                fontSize = 10.sp, // 小号字
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary
            )
        }
        Text( // 提示文字
            text,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface // 文字色
        )
    }
}

/**
 * 电池优化豁免引导项（§5.43）：圆形序号徽章 + 文案 + 一键豁免按钮/状态回显。
 *
 * 背景：ColorOS 夜间会把无障碍服务从启用列表移除（2026-09-28/29 日志实录：凌晨 6 点
 * 服务断开，用户次日亮屏手动恢复），进程本身未被杀（看门狗 WorkManager 持续在跑）。
 * 双进程互相拉活、无声音乐等"拉活进程"类手段对此无效，真正有效的系统级手段是
 * 电池优化豁免（Doze/待机白名单）——参考 GKD/李跳跳同款工具的标准做法。
 *
 * 交互：
 * - 未豁免：右侧显示"去设置"按钮，点击弹出系统确认弹窗
 *   （ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS，一步完成，优于纯文字引导）；
 * - 已豁免：右侧显示绿色"已豁免"文字，告知用户无需重复操作；
 * - 从系统弹窗返回（ON_RESUME）时自动刷新豁免状态。
 * - 部分ROM拦截该弹窗时兜底跳转电池优化白名单列表页（ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS）。
 */
@Composable // 标记为 Composable
internal fun BatteryOptimizeTip() { // 电池优化豁免引导项（保活提示 2）
    val context = LocalContext.current // 取当前上下文（查豁免状态/发意图）
    val pm = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager } // 电源管理器（懒取一次）
    // 豁免状态：初始查询一次，ON_RESUME（从系统弹窗返回）时刷新
    var ignored by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName)) } // 豁免状态
    val lifecycleOwner = LocalLifecycleOwner.current // 取当前生命周期属主（页面级，ON_RESUME 监听）
    DisposableEffect(lifecycleOwner) { // 生命周期绑定（属主变化时重建观察者）
        val observer = LifecycleEventObserver { _, event -> // 生命周期事件观察者
            if (event == Lifecycle.Event.ON_RESUME) { // 页面回到前台（从系统设置弹窗返回）
                ignored = pm.isIgnoringBatteryOptimizations(context.packageName) // 刷新豁免状态
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer) // 注册观察者
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) } // 离开组合时移除观察者
    }
    Row( // 横向布局
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box( // 序号徽章（与 KeepAliveTip 同款样式）
            Modifier.size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape), // 圆形主色背景
            contentAlignment = Alignment.Center // 居中
        ) {
            Text( // 序号文字
                "2", // 序号
                fontSize = 10.sp, // 小号字
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary
            )
        }
        Text( // 提示文字（占满剩余宽度，与右侧按钮对齐）
            "电池优化豁免（允许后台运行，防夜间服务被移除）",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface, // 文字色
            modifier = Modifier.weight(1f) // 占满剩余宽度
        )
        if (ignored) { // 已豁免：绿色状态文字，无需再操作
            Text( // 状态文字
                "已豁免",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF2E7D32) // 绿色（深浅色模式下均可读）
            )
        } else { // 未豁免：显示一键设置按钮
            androidx.compose.material3.TextButton( // 文字按钮（轻量，不抢视觉）
                onClick = { // 点击发起豁免
                    try { // 优先系统确认弹窗（一步完成）
                        val intent = Intent( // 构造豁免请求意图
                            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, // 动作：请求豁免
                            Uri.parse("package:${context.packageName}") // 数据：指定小狐包名
                        )
                        context.startActivity(intent) // 弹出系统确认弹窗
                    } catch (e: Exception) { // 部分 ROM 拦截该弹窗
                        Logger.w("电池豁免弹窗拉起失败，回退白名单列表页", e) // 记录失败
                        try { // 兜底：跳电池优化白名单列表页（用户手动找到小狐勾选）
                            context.startActivity( // 发起列表页意图
                                Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) // 动作：白名单列表
                            )
                        } catch (ignoredEx: Exception) { // 列表页也拉不起来
                            Logger.w("电池优化白名单页也拉起失败", ignoredEx) // 记录失败
                            android.widget.Toast.makeText( // 主线程 Toast 提示用户
                                context, // 上下文
                                "请到 系统设置 → 电池 → 更多 设置小狐为不允许优化", // 兜底文字引导
                                android.widget.Toast.LENGTH_SHORT // 短时展示
                            ).show() // 显示
                        }
                    }
                }
            ) {
                Text( // 按钮文字
                    "去设置",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
