package com.ltt.gkd.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// 设置页通用组件：分区标题、卡片、开关项、点击项、图标徽章（2026-12-04 自 SettingsScreen.kt 拆出，行为不变）

/** 分区标题：primary 色、12sp 粗体小标题，用于卡片上方分组提示。 */
@Composable // 标记为 Composable
internal fun SectionTitle(text: String) { // 分区标题
    Text( // 文本
        text = text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary, // 主色
        modifier = Modifier.padding(start = 4.dp) // 左间距
    )
}

/** 设置卡片容器：surface 色圆角（12dp）Surface，包裹一组设置项。 */
@Composable // 标记为 Composable
internal fun SettingsCard(content: @Composable () -> Unit) { // 卡片容器
    Surface( // Surface 容器
        modifier = Modifier.fillMaxWidth(), // 占满
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface // surface 色
    ) {
        Column { content() } // 纵向包裹内容
    }
}

/** 卡片内分隔线：1dp 高、surfaceVariant 色，分隔卡片内的相邻设置项。 */
@Composable // 标记为 Composable
internal fun CardDivider() { // 分隔线
    Box( // 容器
        Modifier
            .fillMaxWidth() // 占满
            .height(1.dp) // 高度
            .background(MaterialTheme.colorScheme.surfaceVariant) // 背景色
    )
}

/**
 * 开关设置项：图标徽章 + 标题/副标题 + 右侧 Switch。
 *
 * @param icon 左侧图标。
 * @param iconBg 图标徽章背景色。
 * @param iconTint 图标徽章前景色。
 * @param title 主标题。
 * @param subtitle 副标题（描述）。
 * @param checked 开关是否选中。
 * @param onCheckedChange 开关切换回调。
 * @param onRowClick 整行点击回调；为 null 时只有右侧开关可交互。
 */
@Composable // 标记为 Composable
internal fun ToggleItem( // 开关设置项
    icon: ImageVector, // 图标
    iconBg: androidx.compose.ui.graphics.Color, // 背景色
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    subtitle: String,
    checked: Boolean, // 状态
    onCheckedChange: (Boolean) -> Unit, // 切换回调
    onRowClick: (() -> Unit)? = null, // 整行点击回调（默认无）
    enabled: Boolean = true // 是否可交互（无底层能力时置灰）
) {
    Row( // 横向布局
        Modifier.fillMaxWidth() // 占满
            .then(if (onRowClick != null) Modifier.clickable(onClick = onRowClick) else Modifier) // 有整行回调时才可点
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(icon, iconBg, iconTint) // 图标徽章
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) { // 文本列
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled) // 开关
    }
}

/**
 * 点击设置项：图标徽章 + 标题/副标题，整行可点击跳转。
 *
 * @param icon 左侧图标。
 * @param iconBg 图标徽章背景色。
 * @param iconTint 图标徽章前景色。
 * @param title 主标题。
 * @param subtitle 副标题（描述）。
 * @param onClick 整行点击回调。
 */
@Composable // 标记为 Composable
internal fun ClickItem( // 点击设置项
    icon: ImageVector, // 图标
    iconBg: androidx.compose.ui.graphics.Color, // 背景色
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit // 点击回调
) {
    Row( // 横向布局
        Modifier.fillMaxWidth().clickable(onClick = onClick) // 整行点击
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(icon, iconBg, iconTint) // 图标徽章
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) { // 文本列
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * 图标徽章：30dp 圆角方块包裹 18dp 图标，用于设置项左侧视觉标识。
 *
 * @param icon 徽章内图标。
 * @param bg 徽章背景色。
 * @param tint 图标着色。
 */
@Composable // 标记为 Composable
internal fun IconBadge( // 图标徽章
    icon: ImageVector, // 图标
    bg: androidx.compose.ui.graphics.Color, // 背景色
    tint: androidx.compose.ui.graphics.Color
) {
    Box( // 容器
        Modifier.size(30.dp).background(bg, RoundedCornerShape(8.dp)), // 圆角背景
        contentAlignment = Alignment.Center // 居中
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp)) // 图标
    }
}
