package com.ltt.gkd.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 小狐统一设计组件（2026-12-04 UI 重构，方案-设置页与UI重构）。
 *
 * 延续首页语言（深青绿主色、圆形电源按钮、胶囊导航），三个标志：
 * 状态圆点（首页电源圆的缩小版）、自带标题行的功能卡片、统一的设置行。
 */

/** 状态等级：正常 / 需处理 / 待确认（无系统接口、需用户手动确认）。 */
enum class FoxStatus { OK, WARN, MANUAL }

/** 琥珀色：需处理（与首页主色形成冷暖对比，比红色温和）。 */
private val Amber = Color(0xFFE08A00)

@Composable
fun foxStatusColor(status: FoxStatus): Color = when (status) {
    FoxStatus.OK -> MaterialTheme.colorScheme.primary
    FoxStatus.WARN -> Amber
    FoxStatus.MANUAL -> MaterialTheme.colorScheme.outline
}

/**
 * 状态圆点：正常为实心主色圆 + 对勾；需处理为琥珀色圆 + 待处理数量。
 *
 * @param pending 需处理项数量（[ok] 为 false 时显示）
 */
@Composable
fun FoxStatusOrb(ok: Boolean, pending: Int, size: Dp = 52.dp) {
    val color = if (ok) MaterialTheme.colorScheme.primary else Amber
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.size(size + 10.dp).border(2.dp, color.copy(alpha = 0.25f), CircleShape))
        Surface(shape = CircleShape, color = color, shadowElevation = 4.dp, modifier = Modifier.size(size)) {
            Box(contentAlignment = Alignment.Center) {
                if (ok) {
                    Icon(Icons.Filled.Check, contentDescription = "正常", tint = Color.White, modifier = Modifier.size(size * 0.5f))
                } else {
                    Text("$pending", color = Color.White, fontSize = (size.value * 0.4f).sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * 功能卡片：自带标题行（圆形图标徽章 + 标题），内容为若干 [FoxRow]，行间自动加分隔线由调用方用 [FoxDivider]。
 *
 * @param accent 徽章颜色（不同功能区用不同色，便于一眼区分）
 */
@Composable
fun FoxCard(
    title: String,
    icon: ImageVector,
    accent: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(vertical = 6.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(28.dp).background(accent.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center
                ) { Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp)) }
                Spacer(Modifier.width(10.dp))
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            }
            content()
        }
    }
}

/** 卡片内分隔线（从文字起始处开始，避开左侧图标列）。 */
@Composable
fun FoxDivider() {
    HorizontalDivider(
        Modifier.padding(start = 56.dp, end = 16.dp),
        thickness = 0.6.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    )
}

/** 行尾控件：开关 / 箭头 / 胶囊按钮 / 纯文字（三选一 + 文字补充）。 */
sealed interface FoxTrailing {
    data class Toggle(val checked: Boolean, val onChange: (Boolean) -> Unit) : FoxTrailing
    data object Arrow : FoxTrailing
    data class Action(val label: String, val onClick: () -> Unit) : FoxTrailing
    data class Value(val text: String) : FoxTrailing
}

/**
 * 统一设置行：左圆形图标（可选）+ 标题/副标题 + 行尾控件。
 *
 * @param onClick 整行点击；Toggle 行未传时点击整行即切换开关
 */
@Composable
fun FoxRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailing: FoxTrailing = FoxTrailing.Arrow,
    status: FoxStatus? = null,
    onClick: (() -> Unit)? = null
) {
    val rowClick = onClick ?: (trailing as? FoxTrailing.Toggle)?.let { t -> { t.onChange(!t.checked) } }
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (rowClick != null) Modifier.clickable(onClick = rowClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(18.dp))
        } else {
            Spacer(Modifier.width(40.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                if (status != null) {
                    Spacer(Modifier.width(8.dp))
                    FoxStatusChip(status)
                }
            }
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(10.dp))
        when (trailing) {
            is FoxTrailing.Toggle -> Switch(checked = trailing.checked, onCheckedChange = trailing.onChange)
            FoxTrailing.Arrow -> Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                tint = MaterialTheme.colorScheme.outline
            )
            is FoxTrailing.Action -> FoxPill(trailing.label, onClick = trailing.onClick)
            is FoxTrailing.Value -> Text(trailing.text, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
        }
    }
}

/** 胶囊按钮（与首页、底部导航同一形状语言）。 */
@Composable
fun FoxPill(label: String, filled: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .clickable(onClick = onClick)
            .background(if (filled) scheme.primary else scheme.primaryContainer, RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            color = if (filled) scheme.onPrimary else scheme.onPrimaryContainer
        )
    }
}

/** 状态胶囊标签：正常 / 需处理 / 待确认。 */
@Composable
fun FoxStatusChip(status: FoxStatus) {
    val color = foxStatusColor(status)
    val text = when (status) {
        FoxStatus.OK -> "正常"
        FoxStatus.WARN -> "需处理"
        FoxStatus.MANUAL -> "待确认"
    }
    Text(
        text,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        color = color,
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(50))
            .padding(horizontal = 7.dp, vertical = 1.dp)
    )
}

/** 页面大标题（设置页、服务状态页共用）。 */
@Composable
fun FoxPageTitle(text: String) {
    Text(
        text,
        fontSize = 24.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 4.dp)
    )
}

/** 卡片外的小段说明（灰色小字）。 */
@Composable
fun FoxNote(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 6.dp)
    )
}

/** 统一的卡片间距（页面纵向排列用）。 */
val FoxSpacing: Arrangement.Vertical = Arrangement.spacedBy(14.dp)
