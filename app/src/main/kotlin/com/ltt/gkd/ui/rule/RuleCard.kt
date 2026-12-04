package com.ltt.gkd.ui.rule

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleSource
import com.ltt.gkd.ui.theme.AccentPurple
import com.ltt.gkd.ui.theme.PurpleBadgeBg
import com.ltt.gkd.ui.theme.DarkAccentPurple
import com.ltt.gkd.ui.theme.DarkPurpleBadgeBg
import com.ltt.gkd.ui.theme.AccentAmber
import com.ltt.gkd.ui.theme.AmberBadgeBg
import com.ltt.gkd.ui.theme.DarkAccentAmber
import com.ltt.gkd.ui.theme.DarkAmberBadgeBg
import com.ltt.gkd.ui.theme.AccentBlue
import com.ltt.gkd.ui.theme.BlueBadgeBg
import com.ltt.gkd.ui.theme.DarkAccentBlue
import com.ltt.gkd.ui.theme.DarkBlueBadgeBg
import androidx.compose.foundation.isSystemInDarkTheme

// 规则卡片与徽章（2026-12-04 自 RulesScreen.kt 拆出，行为不变）

/**
 * 单条规则卡片：标题 + 来源徽章 + 包名/优先级 + 删除按钮 + 开关。
 *
 * @param rule 规则数据。
 * @param active 是否激活（enabled 且未在禁用集合中），决定开关选中态。
 * @param onToggle 开关切换回调。
 * @param onClick 点击卡片回调；为 null 时卡片不可点击（内置 Tab）。
 * @param onDelete 删除按钮回调；为 null 时不显示删除按钮。
 * @param showUsage 是否展示社区数据（作者、使用量、热门徽章）。
 * @param uploadedUsage 本地"已分享"规则从订阅同步回来的社区使用量；null 表示尚未同步到。
 */
@Composable // 标记为 Composable
internal fun RuleCard( // 单条规则卡片
    rule: Rule, // 规则
    active: Boolean, // 是否激活
    onToggle: (Boolean) -> Unit, // 开关切换
    onClick: (() -> Unit)?, // 点击回调，可为空
    onDelete: (() -> Unit)?, // 删除回调，可为空
    showUsage: Boolean = false, // 是否展示社区使用量数据
    uploadedUsage: Int? = null, // 已分享本地规则同步回来的使用量
    overriddenBy: RuleSource? = null // 被哪种来源覆盖（null 表示当前生效）
) {
    Surface( // 卡片容器
        modifier = Modifier.fillMaxWidth().then(
            if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier // 可点击则附加
        ),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface // 背景色
    ) {
        Row( // 横向布局
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) { // 左侧信息列占满
                Row(verticalAlignment = Alignment.CenterVertically) { // 标题行
                    Text( // 规则名
                        rule.name, // 名称
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold, // 半粗体
                        modifier = Modifier.weight(1f, fill = false) // 不强制填满
                    )
                    Spacer(Modifier.width(6.dp))
                    // 已分享徽章：本地规则被上传到社区时展示的特殊标记
                    if (rule.uploaded) { // 该本地规则已分享
                        UploadedBadge() // "已分享"徽章
                        Spacer(Modifier.width(4.dp)) // 与其它徽章间距
                    }
                    // 热门徽章：使用量达到阈值时展示，排在来源徽章之前
                    if (showUsage && rule.subscribers >= HOT_SUBSCRIBER_THRESHOLD) { // 达到热门阈值
                        HotBadge() // 热门徽章
                        Spacer(Modifier.width(4.dp)) // 与来源徽章间距
                    }
                    SourceBadge(rule.source) // 来源徽章
                    if (overriddenBy != null) { // 该规则已被更高优先级来源接管
                        Spacer(Modifier.width(4.dp)) // 与来源徽章间距
                        OverriddenBadge(overriddenBy) // "订阅覆盖/本地覆盖"标记
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row( // 副信息行
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text( // 包名
                        rule.packageName.ifEmpty { "(通用兜底)" }, // 空包名显示兜底
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f, fill = false) // 不强制填满
                    )
                    Text( // 优先级
                        "优先级：${rule.priority}", // 文案带值
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (rule.uploaded) { // 已分享本地规则：展示与订阅同步回来的使用量（Gist 订阅数）
                    val dark = isSystemInDarkTheme() // 深色模式判断
                    val hasUsage = uploadedUsage != null && uploadedUsage > 0 // 是否已有使用量
                    val emphasis = if (dark) DarkAccentBlue else AccentBlue // 强调蓝（深色适配）
                    Spacer(Modifier.height(4.dp)) // 与上一行间距
                    Row( // 使用量行
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon( // 使用量图标
                            Icons.Filled.Whatshot, contentDescription = null, // 无障碍描述留空
                            tint = if (hasUsage) emphasis else MaterialTheme.colorScheme.outline, // 有使用量时蓝色强调
                            modifier = Modifier.size(12.dp) // 图标尺寸
                        )
                        Text( // 使用量文案（鼓励用户上传分享）
                            when { // 按同步状态分支
                                uploadedUsage == null -> "已分享，同步后显示使用量" // 尚未同步到使用量
                                uploadedUsage > 0 -> "已被 ${formatCount(uploadedUsage)} 人使用 · 感谢分享" // 已被他人使用
                                else -> "已分享，暂无使用量" // 已同步但使用量为 0
                            },
                            fontSize = 11.sp,
                            color = if (hasUsage) emphasis else MaterialTheme.colorScheme.onSurfaceVariant, // 有使用量时蓝色强调
                            maxLines = 1 // 单行
                        )
                    }
                }
                if (showUsage) { // 展示社区数据行：作者 + 使用量
                    Spacer(Modifier.height(4.dp)) // 与上一行间距
                    Row( // 作者/使用量行
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon( // 作者图标
                            Icons.Filled.Person, contentDescription = null, // 无障碍描述留空
                            tint = MaterialTheme.colorScheme.outline, // 灰色
                            modifier = Modifier.size(12.dp) // 图标尺寸
                        )
                        Text( // 作者名
                            rule.author.ifEmpty { "匿名" }, // 空作者显示匿名
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, // 单行
                            modifier = Modifier.weight(1f, fill = false) // 不强制填满
                        )
                        Icon( // 使用量图标
                            Icons.Filled.Whatshot, contentDescription = null, // 无障碍描述留空
                            tint = MaterialTheme.colorScheme.outline, // 灰色
                            modifier = Modifier.size(12.dp) // 图标尺寸
                        )
                        Text( // 使用量文案
                            "使用 ${formatCount(rule.subscribers)}", // 格式化后的使用量
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (onDelete != null) { // 有删除回调
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) { // 删除按钮
                    Icon( // 删除图标
                        Icons.Filled.Delete, // 删除图标
                        contentDescription = "删除", // 无障碍描述
                        tint = MaterialTheme.colorScheme.outline, // 灰色
                        modifier = Modifier.size(18.dp) // 图标尺寸
                    )
                }
            }
            Switch(checked = active, onCheckedChange = onToggle) // 启用开关
        }
    }
}

/**
 * 规则来源徽章：本地/订阅/内置三种来源对应不同底色与文案。
 *
 * @param source 规则来源枚举。
 */
@Composable // 标记为 Composable
internal fun SourceBadge(source: RuleSource) { // 来源徽章
    val dark = isSystemInDarkTheme() // 判断当前是否深色模式
    // 按来源取背景/前景色，订阅徽章在深色模式使用暗色变体
    val (bg, fg) = when (source) { // 解构背景与前景色
        RuleSource.LOCAL -> MaterialTheme.colorScheme.primaryContainer to // 本地：主容器色
                MaterialTheme.colorScheme.onPrimaryContainer // 主容器前景色
        RuleSource.SUBSCRIBED -> (if (dark) DarkPurpleBadgeBg else PurpleBadgeBg) to (if (dark) DarkAccentPurple else AccentPurple) // 订阅：紫色徽章（深色适配）
        RuleSource.BUILT_IN -> MaterialTheme.colorScheme.surfaceVariant to // 内置：surface 变体
                MaterialTheme.colorScheme.onSurfaceVariant // surface 变体前景
    }
    // 来源对应中文文案
    val label = when (source) { // 取中文标签
        RuleSource.LOCAL -> "本地" // 本地
        RuleSource.SUBSCRIBED -> "订阅" // 订阅
        RuleSource.BUILT_IN -> "内置" // 内置
    }
    Text( // 徽章文本
        label,
        fontSize = 9.sp, // 极小字号
        color = fg,
        modifier = Modifier // 修饰符链
            .background(bg, RoundedCornerShape(8.dp)) // 圆角背景
            .padding(horizontal = 7.dp, vertical = 2.dp)
    )
}

/**
 * 覆盖徽章：提示该规则虽然仍在列表中，但匹配时已被更高优先级来源的同 ID 规则取代。
 *
 * @param source 接管该规则的来源。
 */
@Composable // 标记为 Composable
internal fun OverriddenBadge(source: RuleSource) { // 覆盖徽章
    val label = if (source == RuleSource.SUBSCRIBED) "订阅覆盖" else "本地覆盖" // 按来源取文案
    Text( // 徽章文本
        label,
        fontSize = 9.sp, // 极小字号
        color = MaterialTheme.colorScheme.outline, // 灰色，避免与生效来源混淆
        modifier = Modifier // 修饰符链
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.10f), RoundedCornerShape(8.dp)) // 浅灰底
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

/** 热门阈值：使用量（订阅数）达到该值的规则展示"热门"徽章。 */
private const val HOT_SUBSCRIBER_THRESHOLD = 10 // 热门规则的使用量阈值

/**
 * 将使用量数字格式化为紧凑中文样式，避免卡片上出现过长数字。
 *
 * - >= 10000：显示为 "X.Y万"（保留一位小数，整万时省略小数）
 * - >= 1000：显示为 "X.Yk"（保留一位小数，整千时省略小数）
 * - 其余：原样显示
 *
 * @param n 使用量（订阅数）
 * @return 格式化后的字符串
 */
internal fun formatCount(n: Int): String = when { // 按数量级分支
    n >= 10_000 -> { // 万级
        val v = n / 10_000.0 // 换算为万
        if (v >= 100) "${v.toInt()}万" else trimDecimal(v) + "万" // 大于 100 万取整，否则保留一位小数
    }
    n >= 1_000 -> { // 千级
        val v = n / 1_000.0 // 换算为千
        trimDecimal(v) + "k" // 保留一位小数
    }
    else -> n.toString() // 小于 1000 原样显示
}

/** 保留一位小数，若小数为 0 则只保留整数部分（如 2.0 -> "2"，2.5 -> "2.5"）。 */
internal fun trimDecimal(v: Double): String { // 裁剪多余小数
    val rounded = kotlin.math.round(v * 10) / 10 // 四舍五入到一位小数
    return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString() // 整数值去掉小数
}

/**
 * 热门徽章：火焰图标 + "热门"文案，使用琥珀色（深色模式自动切换暗色变体）。
 */
@Composable // 标记为 Composable
internal fun HotBadge() { // 热门徽章
    val dark = isSystemInDarkTheme() // 判断深色模式
    val bg = if (dark) DarkAmberBadgeBg else AmberBadgeBg // 背景色（深色适配）
    val fg = if (dark) DarkAccentAmber else AccentAmber // 前景色（深色适配）
    Row( // 横向布局
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier // 修饰符链
            .background(bg, RoundedCornerShape(8.dp)) // 圆角背景
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Icon( // 火焰图标
            Icons.Filled.Whatshot, contentDescription = null, // 无障碍描述留空
            tint = fg,
            modifier = Modifier.size(10.dp) // 图标尺寸
        )
        Spacer(Modifier.width(2.dp)) // 图标与文字间距
        Text( // 徽章文本
            "热门",
            fontSize = 9.sp, // 极小字号
            color = fg
        )
    }
}

/**
 * 已分享徽章：星标图标 + "已分享"文案，使用蓝色（深色模式自动切换暗色变体）。
 *
 * 用于标记当前用户已上传到社区的本地规则，配合卡片上的使用量联动，
 * 让"上传分享"这件事有可见的正反馈。
 */
@Composable // 标记为 Composable
internal fun UploadedBadge() { // 已分享徽章
    val dark = isSystemInDarkTheme() // 判断深色模式
    val bg = if (dark) DarkBlueBadgeBg else BlueBadgeBg // 背景色（深色适配）
    val fg = if (dark) DarkAccentBlue else AccentBlue // 前景色（深色适配）
    Row( // 横向布局
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier // 修饰符链
            .background(bg, RoundedCornerShape(8.dp)) // 圆角背景
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Icon( // 星标图标
            Icons.Filled.Star, contentDescription = null, // 无障碍描述留空
            tint = fg,
            modifier = Modifier.size(10.dp) // 图标尺寸
        )
        Spacer(Modifier.width(2.dp)) // 图标与文字间距
        Text( // 徽章文本
            "已分享",
            fontSize = 9.sp, // 极小字号
            color = fg
        )
    }
}
