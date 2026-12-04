package com.ltt.gkd.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import com.ltt.gkd.data.history.SkipHistoryStore
import com.ltt.gkd.data.history.SkipRecord
import com.ltt.gkd.ui.chart.WeekTrendChart
import com.ltt.gkd.ui.theme.AccentAmber
import com.ltt.gkd.ui.theme.AccentBlue
import com.ltt.gkd.ui.theme.AccentOrange
import com.ltt.gkd.ui.theme.AccentPurple
import com.ltt.gkd.ui.theme.AmberBadgeBg
import com.ltt.gkd.ui.theme.BlueBadgeBg
import com.ltt.gkd.ui.theme.DarkAccentAmber
import com.ltt.gkd.ui.theme.DarkAccentBlue
import com.ltt.gkd.ui.theme.DarkAccentOrange
import com.ltt.gkd.ui.theme.DarkAccentPurple
import com.ltt.gkd.ui.theme.DarkAmberBadgeBg
import com.ltt.gkd.ui.theme.DarkBlueBadgeBg
import com.ltt.gkd.ui.theme.DarkOrangeBadgeBg
import com.ltt.gkd.ui.theme.DarkPurpleBadgeBg
import com.ltt.gkd.ui.theme.OrangeBadgeBg
import com.ltt.gkd.ui.theme.PurpleBadgeBg
import com.ltt.gkd.util.formatNumber
import com.ltt.gkd.util.relativeTime
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow

/**
 * 跳过记录页（UI v5 ②）。
 *
 * 顶部累计大数字 + 今日/本周/本月统计，下方最近跳过列表。
 *
 * @param history 跳过记录存储，提供记录流、清空与按时间段计数能力。
 * @param totalSkipFlow 累计跳过次数流，展示在顶部大数字位置。
 * @param onBack 点击返回按钮回调，回到首页。
 */
@OptIn(ExperimentalMaterial3Api::class) // 启用实验性 API
@Composable // 标记为 Composable
fun HistoryScreen( // 跳过记录主组件
    history: SkipHistoryStore, // 历史存储
    totalSkipFlow: Flow<Int>, // 累计跳过流
    onBack: () -> Unit, // 返回回调
    onResetTotal: () -> Unit = {} // 清空时一并重置累计次数（2026-12-04：取代首页「重置」按钮）
) {
    val records by history.records.collectAsState() // 收集记录流
    val total by totalSkipFlow.collectAsState(initial = 0) // 收集累计流，默认 0

    var showClearDialog by remember { mutableStateOf(false) } // 是否显示清空对话框

    val today = history.countSince(history.startOfToday()) // 今日跳过数
    val week = history.countSince(history.startOfWeek()) // 本周跳过数
    val month = history.countSince(history.startOfMonth()) // 本月跳过数

    if (showClearDialog) { // 显示清空对话框
        AlertDialog( // 对话框
            onDismissRequest = { showClearDialog = false }, // 关闭即清空状态
            title = { Text("清空跳过记录") },
            text = { Text("将清空全部跳过记录，并把累计跳过次数归零，确定继续吗？") }, // 内容
            confirmButton = { // 确认按钮
                TextButton(onClick = { // 点击清空
                    history.clear() // 清空记录
                    onResetTotal() // 累计次数归零
                    showClearDialog = false // 关闭对话框
                }) { Text("清空") }
            },
            dismissButton = { // 取消按钮
                TextButton(onClick = { showClearDialog = false }) { Text("取消") }
            }
        )
    }

    Scaffold( // 骨架
        topBar = { // 顶部栏
            TopAppBar( // 顶部应用栏
                title = { Text("跳过记录") },
                navigationIcon = { // 返回按钮
                    IconButton(onClick = onBack) { // 点击触发返回
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") // 返回箭头
                    }
                },
                actions = { // 操作区
                    if (records.isNotEmpty() || total > 0) { // 有记录或累计不为零才显示清空
                        IconButton(onClick = { showClearDialog = true }) { // 点击弹对话框
                            Icon(Icons.Filled.DeleteOutline, contentDescription = "清空记录") // 删除图标
                        }
                    }
                }
            )
        }
    ) { inner -> // 内容区
        Column(Modifier.fillMaxSize().padding(inner)) { // 纵向容器
            // ---- 顶部统计 ----
            Column( // 统计列
                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), // 上下间距
                horizontalAlignment = Alignment.CenterHorizontally // 水平居中
            ) {
                Text( // 累计大数字
                    formatNumber(total), // 千分位格式化
                    fontSize = 42.sp, // 大字号
                    fontWeight = FontWeight.ExtraBold, // 特粗体
                    color = MaterialTheme.colorScheme.primary // 主色
                )
                Text( // 累计跳过标签
                    "累计跳过",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row( // 时段统计行
                    Modifier.padding(top = 14.dp).fillMaxWidth(), // 上间距，占满
                    horizontalArrangement = Arrangement.Center // 居中
                ) {
                    PeriodStat(today, "今日") // 今日统计
                    StatDivider() // 分隔
                    PeriodStat(week, "本周") // 本周统计
                    StatDivider() // 分隔
                    PeriodStat(month, "本月") // 本月统计
                }
            }

            Spacer(Modifier.height(12.dp))

            // ---- 7 天趋势柱状图 ----
            if (records.isNotEmpty()) { // 有记录才显示图表
                WeekTrendChart(history.dailyCounts7d()) // 7 天柱状图
                Spacer(Modifier.height(12.dp)) // 图表与列表间距
            }

            Text( // 列表标题
                "最近跳过",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold, // 半粗体
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, bottom = 4.dp) // 左右间距
            )

            if (records.isEmpty()) { // 无记录
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { // 居中容器
                    Text( // 空态提示
                        "还没有跳过记录\n开启服务后自动记录",
                        color = MaterialTheme.colorScheme.outline,
                        fontSize = 13.sp
                    )
                }
            } else { // 有记录
                LazyColumn( // 列表
                    Modifier.fillMaxSize().padding(horizontal = 14.dp), // 水平内边距
                    verticalArrangement = Arrangement.spacedBy(8.dp) // 项间距
                ) {
                    items(records, key = { it.timestamp.toString() + it.packageName }) { rec -> // 时间戳+包名作 key
                        HistoryItem(rec) // 单条记录卡片
                    }
                }
            }
        }
    }
}

/**
 * 时段统计项：数字 + 标签（今日/本周/本月）。
 *
 * @param num 该时段的跳过次数。
 * @param label 时段名称，显示在数字下方。
 */
@Composable // 标记为 Composable
private fun PeriodStat(num: Int, label: String) { // 时段统计项
    Column( // 纵向容器
        modifier = Modifier.padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally // 居中
    ) {
        Text( // 数量
            num.toString(), // 转字符串
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface // 主文字色
        )
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) // 标签
    }
}

/** 时段统计项之间的细分隔线（28dp 高、1dp 宽）。 */
@Composable // 标记为 Composable
private fun StatDivider() { // 时段分隔线
    Box( // 容器
        Modifier
            .height(28.dp) // 高度
            .width(1.dp) // 宽度
            .background(MaterialTheme.colorScheme.surfaceVariant) // 背景色
    )
}

/**
 * 单条跳过记录卡片：应用色块首字 + 应用名 + 场景徽章 + 操作描述 + 相对时间。
 *
 * @param rec 单条跳过记录数据。
 */
@Composable // 标记为 Composable
private fun HistoryItem(rec: SkipRecord) { // 单条记录卡片
    val dark = isSystemInDarkTheme() // 判断当前是否深色模式
    // 场景徽章文案与配色：按 scene 字段映射到对应背景/前景色，深色模式使用暗色变体
    val (badgeText, badgeBg, badgeFg) = when (rec.scene) { // 解构文案与配色
        "SPLASH" -> if (dark) Triple("开屏", DarkBlueBadgeBg, DarkAccentBlue) else Triple("开屏", BlueBadgeBg, AccentBlue)       // 开屏广告：蓝色徽章
        "POPUP" -> if (dark) Triple("弹窗", DarkOrangeBadgeBg, DarkAccentOrange) else Triple("弹窗", OrangeBadgeBg, AccentOrange)    // 弹窗广告：橙色徽章
        "BANNER" -> if (dark) Triple("Banner", DarkPurpleBadgeBg, DarkAccentPurple) else Triple("Banner", PurpleBadgeBg, AccentPurple) // 横幅广告：紫色徽章
        else -> if (dark) Triple("其他", DarkAmberBadgeBg, DarkAccentAmber) else Triple("其他", AmberBadgeBg, AccentAmber)         // 其他场景：琥珀色兜底
    }
    Row( // 横向卡片
        Modifier
            .fillMaxWidth()
            .background( // 背景
                MaterialTheme.colorScheme.surface, // surface 色
                RoundedCornerShape(12.dp)
            )
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 应用色块首字
        Box( // 应用色块
            Modifier.size(32.dp).background(appColor(rec.packageName), RoundedCornerShape(8.dp)), // 按包名取色
            contentAlignment = Alignment.Center // 居中
        ) {
            Text( // 首字符
                rec.appName.take(1), // 取第一个字
                color = Color.White, // 白色
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) { // 中间信息列
            Row(verticalAlignment = Alignment.CenterVertically) { // 应用名行
                Text(rec.appName, fontSize = 13.sp, fontWeight = FontWeight.Medium) // 应用名
                Spacer(Modifier.width(4.dp))
                Text( // 场景徽章
                    badgeText,
                    fontSize = 9.sp, // 极小字号
                    color = badgeFg,
                    modifier = Modifier // 修饰符链
                        .background(badgeBg, RoundedCornerShape(6.dp)) // 圆角背景
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Text( // 操作描述
                buildActionDesc(rec), // 描述
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text( // 相对时间
            relativeTime(rec.timestamp), // 相对时间文案
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.outline
        )
    }
}

private fun buildActionDesc(rec: SkipRecord): String { // 构造动作描述
    val action = when (rec.action) { // 动作类型转中文
        "CLICK_NODE" -> "点击" // 点击节点
        "CLICK_COORD" -> "坐标点击" // 坐标点击
        "BACK" -> "返回键" // 返回键
        "GESTURE_TAP" -> "手势点击" // 手势点击
        else -> "处理" // 兜底
    }
    val matched = rec.matchedText.ifEmpty { "跳过" } // 空匹配文本兜底
    return "匹配 \"$matched\" → $action" // 拼装描述
}

/** 按包名稳定取色（无应用图标时的占位色块）。 */
private fun appColor(pkg: String): Color { // 按包名取色
    val palette = listOf( // 调色板
        Color(0xFF000000), Color(0xFF07C160), Color(0xFFFF6B00), // 黑、微信绿、橙
        Color(0xFFFB7299), Color(0xFF1565C0), Color(0xFF7B1FA2), // B站粉、蓝、紫
        Color(0xFFE65100), Color(0xFF00897B), Color(0xFFC2185B) // 深橙、青绿、深粉
    )
    // 用包名哈希取模，保证同一应用每次显示颜色一致
    val idx = abs(pkg.hashCode()) % palette.size // 哈希取模
    return palette[idx] // 返回对应颜色
}

