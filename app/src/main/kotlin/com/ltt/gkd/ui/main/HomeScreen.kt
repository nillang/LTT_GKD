package com.ltt.gkd.ui.main

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import android.widget.Toast
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ltt.gkd.util.formatNumber

/**
 * 首页（UI v5）：居中超大电源按钮 + 底部"累计跳过 + 累计拦截"双统计（§10.4 任务⑥双支柱）。
 *
 * - 服务开：primary 实心圆 + 脉冲扩散环
 * - 服务关：白底灰边圆
 * - 底部双统计：左"累计跳过"（广告跳过支柱）、右"累计拦截"（通知管理支柱，§10.3）
 *
 * @param serviceOn 无障碍服务是否运行中，决定按钮样式与底部按钮可用状态。
 * @param totalSkip 累计跳过次数，显示在底部左侧大数字位置。
 * @param totalBlocked 累计拦截通知数（§10.3 通知管理），显示在底部右侧大数字位置。
 * @param onToggleService 点击电源按钮回调，通常跳转系统无障碍设置页。
 * @param onViewHistory 点击"查看"回调，进入跳过记录页。
 * @param onResetTotal 点击"重置"回调，清零累计跳过次数。
 */
@OptIn(ExperimentalMaterial3Api::class) // 启用 Material3 实验 API
@Composable // 标记为 Composable 函数
fun HomeScreen( // 首页主组件
    serviceOn: Boolean, // 服务是否运行
    totalSkip: Int, // 累计跳过次数
    onToggleService: () -> Unit, // 点击电源按钮回调
    onViewHistory: () -> Unit, // 查看历史回调
    onResetTotal: () -> Unit, // 重置累计回调
    totalBlocked: Int = 0, // 累计拦截通知数（§10.3，默认 0 兼容旧调用方）
    onBlockedClick: () -> Unit = {}, // 点击"累计拦截"回调（§5.46：跳通知管理页查看趋势/明细）
    servicePending: Boolean = false // 已开启但系统尚未完成绑定（vivo 返回后 5-8 秒窗口）
) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) { // 全屏背景

        // ---- 顶部：小狐标题栏 ----
        CenterAlignedTopAppBar( // 居中标题栏
            title = { // 标题内容
                Text( // 应用名
                    "小狐", // 标题文字
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary // 主色
                )
            },
            colors = TopAppBarDefaults.centerAlignedTopAppBarColors( // 标题栏配色
                containerColor = MaterialTheme.colorScheme.surface // 背景与页面一致
            )
        )

        // ---- 居中：电源按钮 + 状态文字 + 明确的系统设置入口 ----
        val context = LocalContext.current // 用于点击后提示"会打开系统设置"
        val openSystemSettings = { // 圆形按钮与文字按钮共用同一行为，避免两处表现不一致
            Toast.makeText( // 先说明将要发生什么，避免用户以为点的是应用内开关
                context, // 当前上下文
                if (serviceOn) "正在打开系统设置：请在小狐无障碍服务里手动关闭" // 服务运行中
                else "正在打开系统设置：请在小狐无障碍服务里手动开启", // 服务未开启
                Toast.LENGTH_LONG // 长提示，留足阅读时间
            ).show()
            onToggleService() // 跳转系统无障碍设置页
        }
        Column( // 居中纵向容器
            modifier = Modifier.align(Alignment.Center), // 居中对齐到父 Box
            horizontalAlignment = Alignment.CenterHorizontally, // 子项水平居中
            verticalArrangement = Arrangement.spacedBy(14.dp) // 子项垂直间距
        ) {
            ServiceCircle(serviceOn = serviceOn, onClick = openSystemSettings) // 电源按钮组件
            Column( // 状态说明：纯文本，不再作为隐式点击入口
                modifier = Modifier.padding(horizontal = 24.dp), // 左右留白，避免文字贴边
                horizontalAlignment = Alignment.CenterHorizontally, // 居中
                verticalArrangement = Arrangement.spacedBy(4.dp) // 行间距
            ) {
                Text( // 状态主标题
                    when {
                        serviceOn -> "服务运行中" // 已连接
                        servicePending -> "正在连接服务…" // 系统已开启、绑定尚未完成（vivo 5-8 秒窗口）
                        else -> "服务未开启" // 未开启
                    },
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = when {
                        serviceOn -> MaterialTheme.colorScheme.primary // 运行中用主色
                        servicePending -> MaterialTheme.colorScheme.tertiary // 过渡态用第三色，区分"未开启"
                        else -> MaterialTheme.colorScheme.onSurface // 未开启用正文色
                    }
                )
                Text( // 状态副标题
                    when {
                        serviceOn -> "自动跳过广告中"
                        servicePending -> "系统正在绑定，通常需要 5-8 秒"
                        else -> "开启后可自动跳过广告"
                    },
                    fontSize = 12.sp, // 小号字
                    color = MaterialTheme.colorScheme.onSurfaceVariant, // 次要文字色
                    lineHeight = 18.sp // 行高
                )
            }
            Button( // 明确的动作按钮：去系统设置开启/关闭
                onClick = openSystemSettings, // 与圆形电源按钮完全一致
                modifier = Modifier.padding(top = 2.dp) // 与状态文字拉开一点距离
            ) {
                Row( // 图标 + 文案
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp) // 图标与文字间距
                ) {
                    Icon( // 设置图标，让按钮看起来就是"去设置"
                        Icons.Filled.Settings, // 图标
                        contentDescription = null, // 装饰性图标
                        modifier = Modifier.size(16.dp) // 图标尺寸
                    )
                    Text( // 按钮文案
                        when {
                            serviceOn -> "去系统设置关闭"
                            servicePending -> "去系统设置查看" // 过渡态不误导为"还没开"
                            else -> "去系统设置开启"
                        },
                        fontSize = 13.sp
                    )
                }
            }
        }

        // ---- 底部：累计跳过 + 查看/重置 ----
        Column( // 底部纵向容器
            modifier = Modifier // 修饰符链
                .align(Alignment.BottomCenter) // 对齐到底部中心
                .fillMaxWidth()
                .padding(bottom = 24.dp), // 底部留白
            horizontalAlignment = Alignment.CenterHorizontally, // 子项水平居中
            verticalArrangement = Arrangement.spacedBy(10.dp) // 垂直间距
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) { // 双支柱统计并列（§10.4 任务⑥）
                Column( // 左：累计跳过（广告跳过支柱）
                    horizontalAlignment = Alignment.CenterHorizontally, // 居中
                    modifier = Modifier.clickable { onViewHistory() } // 与右侧"累计拦截"一致：点击查看明细
                ) { // 左：累计跳过（广告跳过支柱）
                    Text( // 累计大数字
                        text = formatNumber(totalSkip), // 千分位格式化
                        fontSize = 28.sp, // 大号字
                        fontWeight = FontWeight.Bold,
                        color = if (serviceOn) MaterialTheme.colorScheme.primary // 服务开启用主色
                        else MaterialTheme.colorScheme.outline // 否则用描边色
                    )
                    Text( // 累计跳过标签
                        "累计跳过 ›", // 文案（箭头与右侧一致，明确可点击）
                        fontSize = 11.sp, // 小号字
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column( // 右：累计拦截（通知管理支柱，§10.3；§5.46 点击进入通知管理页）
                    horizontalAlignment = Alignment.CenterHorizontally, // 居中
                    modifier = Modifier.clickable { onBlockedClick() } // 点击跳转通知管理
                ) {
                    Text( // 累计拦截大数字
                        text = formatNumber(totalBlocked), // 千分位格式化
                        fontSize = 28.sp, // 大号字
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.tertiary // 第三色区分支柱（v5 深青绿系）
                    )
                    Text( // 累计拦截标签
                        "累计拦截 ›", // 文案（箭头示意可点击）
                        fontSize = 11.sp, // 小号字
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(2.dp)) // 留一点间距
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { // 按钮横向容器
                MiniPillButton( // 查看按钮
                    text = "查看",
                    icon = Icons.Filled.Visibility, // 图标
                    enabled = true, // 历史记录与服务开关无关，始终可查看
                    filled = true, // 填充样式
                    onClick = onViewHistory // 点击进入历史
                )
                MiniPillButton( // 重置按钮
                    text = "重置",
                    icon = Icons.Filled.Refresh, // 图标
                    enabled = true, // 计数可随时清零，不再因服务关闭而禁用
                    filled = false, // 描边样式
                    onClick = onResetTotal // 点击重置
                )
            }
        }
    }
}

/**
 * 居中电源按钮：服务开启时显示 primary 实心圆并叠加脉冲扩散环动画，
 * 关闭时显示白底灰边圆。
 *
 * @param serviceOn 服务是否运行中，决定圆的填充色与动画。
 * @param onClick 点击按钮回调，用于切换服务状态。
 */
@Composable // 标记为 Composable
private fun ServiceCircle(serviceOn: Boolean, onClick: () -> Unit) { // 电源按钮组件
    val colorScheme = MaterialTheme.colorScheme // 取当前颜色方案

    // 开启时的脉冲扩散环动画
    val transition = rememberInfiniteTransition(label = "pulse") // 创建无限过渡动画
    val pulseScale by transition.animateFloat( // 缩放动画值
        initialValue = 1f, targetValue = 1.18f, // 从 1 到 1.18
        animationSpec = infiniteRepeatable(tween(2000), RepeatMode.Restart), // 2s 重复重启
        label = "scale" // 标签
    )
    val pulseAlpha by transition.animateFloat( // 透明度动画值
        initialValue = 0.25f, targetValue = 0f, // 从 0.25 渐隐到 0
        animationSpec = infiniteRepeatable(tween(2000), RepeatMode.Restart), // 2s 重复
        label = "alpha" // 标签
    )

    Box(contentAlignment = Alignment.Center) { // 居中容器
        if (serviceOn) { // 服务开启才显示脉冲环
            Box( // 脉冲扩散环
                Modifier
                    .size(136.dp) // 比按钮略大
                    .scale(pulseScale) // 应用缩放动画
                    .border(2.dp, colorScheme.primary.copy(alpha = pulseAlpha), CircleShape) // 圆形描边，颜色随动画变透明
            )
        }
        Surface( // 圆形按钮主体
            shape = CircleShape, // 圆形
            color = if (serviceOn) colorScheme.primary else colorScheme.surface, // 开启用主色，关闭用 surface
            shadowElevation = if (serviceOn) 8.dp else 0.dp, // 开启时有阴影
            modifier = Modifier // 修饰符链
                .size(120.dp) // 按钮直径
                .then( // 条件叠加修饰符
                    if (serviceOn) Modifier // 开启时无附加
                    else Modifier.border(3.dp, colorScheme.outlineVariant, CircleShape) // 关闭时加描边
                )
                .clickable(onClick = onClick) // 点击触发回调
        ) {
            Box(contentAlignment = Alignment.Center) { // 按钮内容居中
                Column(horizontalAlignment = Alignment.CenterHorizontally) { // 纵向排列
                    Icon( // 电源图标
                        Icons.Filled.PowerSettingsNew, // 电源图标
                        contentDescription = if (serviceOn) "关闭服务" else "开启服务", // 无障碍描述
                        tint = if (serviceOn) Color.White else colorScheme.outline, // 开启白色，关闭灰色
                        modifier = Modifier.size(38.dp) // 图标大小
                    )
                    Text( // 状态文字
                        if (serviceOn) "运行中" else "已关闭",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold, // 半粗体
                        color = if (serviceOn) Color.White else colorScheme.outline, // 颜色随状态
                        modifier = Modifier.padding(top = 4.dp) // 顶部间距
                    )
                }
            }
        }
    }
}

/**
 * 小型胶囊按钮：图标 + 文本，支持填充/描边两种样式与禁用态。
 *
 * 用于首页底部"查看"与"重置"两个操作入口。
 *
 * @param text 按钮文字。
 * @param icon 按钮图标。
 * @param enabled 是否可点击；为 false 时透明无描边且不响应点击。
 * @param filled true 用 primaryContainer 填充，false 仅描边。
 * @param onClick 点击回调（仅在 enabled=true 时触发）。
 */
@Composable // 标记为 Composable
private fun MiniPillButton( // 胶囊按钮
    text: String, // 文本
    icon: androidx.compose.ui.graphics.vector.ImageVector, // 图标
    enabled: Boolean, // 是否启用
    filled: Boolean, // 是否填充
    onClick: () -> Unit // 点击回调
) {
    val scheme = MaterialTheme.colorScheme // 取当前颜色方案
    Row( // 横向布局
        modifier = Modifier // 修饰符链
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier) // 启用时可点击
            .background( // 背景色
                color = when { // 按状态选色
                    !enabled -> Color.Transparent // 禁用透明
                    filled -> scheme.primaryContainer // 填充用主容器色
                    else -> Color.Transparent // 否则透明
                },
                shape = RoundedCornerShape(16.dp) // 圆角胶囊
            )
            .then( // 描边
                if (!filled) Modifier.border( // 仅描边样式才加边框
                    1.5.dp, // 边框粗细
                    if (enabled) scheme.outline else scheme.outlineVariant, // 启用色与禁用色
                    RoundedCornerShape(16.dp)
                ) else Modifier // 填充样式不附加
            )
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon( // 图标
            icon, contentDescription = null, // 无障碍描述留空
            modifier = Modifier.size(13.dp), // 图标尺寸
            tint = if (enabled) { // 启用色
                if (filled) scheme.onPrimaryContainer else scheme.outline // 填充色与描边色
            } else scheme.outlineVariant // 禁用色
        )
        Text( // 文本
            text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium, // 中粗体
            color = if (enabled) { // 启用色
                if (filled) scheme.onPrimaryContainer else scheme.outline // 填充色与描边色
            } else scheme.outlineVariant // 禁用色
        )
    }
}

