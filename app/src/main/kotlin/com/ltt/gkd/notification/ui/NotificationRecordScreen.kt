package com.ltt.gkd.notification.ui

import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ltt.gkd.notification.data.NotificationActionType
import com.ltt.gkd.notification.data.NotificationRecord
import com.ltt.gkd.notification.data.NotificationRule
import com.ltt.gkd.notification.data.NotificationRuleStore
import com.ltt.gkd.notification.data.NotificationStore
import com.ltt.gkd.ui.chart.WeekTrendChart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.ltt.gkd.util.relativeTime

/**
 * 拦截记录页（§5.46 从通知管理页拆出，首页"累计拦截"入口进入）。
 *
 * 布局（单页滚动）：
 * 0. 顶部统计：累计拦截大数字
 * 1. 7 天拦截趋势柱状图（复用 WeekTrendChart）
 * 2. 最近通知区：命中+放行统一展示，放行可一键"静默"反推规则（§5.45）
 *
 * @param ruleStore 通知规则存储（App 单例，静默按钮生成规则用）
 * @param history 通知历史存储（App 单例）
 * @param onBack 点击返回回调
 */
@OptIn(ExperimentalMaterial3Api::class) // 启用实验性 API
@Composable // 标记为 Composable
fun NotificationRecordScreen( // 拦截记录主组件
    ruleStore: NotificationRuleStore, // 规则存储
    history: NotificationStore, // 历史存储
    onBack: () -> Unit // 返回回调
) {
    val scope = rememberCoroutineScope() // 协程作用域（规则生成/清空的异步写入）
    val rules by ruleStore.rules.collectAsState(initial = emptyList()) // 自定义规则列表（静默去重判断）
    val records by history.records.collectAsState() // 拦截历史状态

    // ---- 统计快照：累计拦截（SILENCED/DISMISSED，唯一统计口径） ----
    val totalBlocked = records.count { // 累计拦截
        it.action == NotificationStore.ACTION_SILENCED || it.action == NotificationStore.ACTION_DISMISSED // 只计拦截动作
    }
    // ---- 清空历史对话框 ----
    var showClearDialog by remember { mutableStateOf(false) } // 清空确认对话框
    // ---- 静默来源对话框状态（§5.45：历史列表"静默"按钮反推规则） ----
    var silenceTarget by remember { mutableStateOf<NotificationRecord?>(null) } // 待静默的通知记录（null = 关闭）

    if (showClearDialog) { // 清空确认对话框
        AlertDialog( // 对话框
            onDismissRequest = { showClearDialog = false }, // 关闭即清状态
            title = { Text("清空拦截历史") }, // 标题
            text = { Text("将清空全部拦截历史（过滤规则不变），确定继续吗？") }, // 内容
            confirmButton = { // 确认按钮
                TextButton(onClick = { // 点击清空
                    history.clear() // 清空历史
                    showClearDialog = false // 关闭对话框
                }) { Text("清空") } // 文案
            },
            dismissButton = { // 取消按钮
                TextButton(onClick = { showClearDialog = false }) { Text("取消") } // 关闭
            }
        )
    }

    // ---- 静默来源对话框（§5.45：历史列表"静默"按钮一键反推规则，FilterBox 式交互） ----
    // UI 防变形（2026-10-15）：① 摘要限 2 行省略，超长标题不再把对话框撑满屏宽；
    // ② 动作按钮从 confirmButton 区移到内容区全宽排列——confirm/dismiss 行空间狭小，
    //    "仅静默「excellent recommendation」渠道"这类长文案会参差换行挤压布局。
    silenceTarget?.let { rec -> // 有待静默的通知
        val context = LocalContext.current // 本地 Context（Toast 用）
        AlertDialog( // 对话框
            onDismissRequest = { silenceTarget = null }, // 点外部关闭
            title = { Text("静默此来源") }, // 标题
            text = { // 内容
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { // 内容列
                    Text( // 通知摘要（限 2 行，超出省略——防超长标题撑变形）
                        "「${rec.appName}」${if (rec.title.isNotBlank()) "：${rec.title}" else ""}", // 应用名+标题
                        fontSize = 13.sp, // 字号
                        maxLines = 2, // 最多 2 行
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis // 溢出省略
                    )
                    Text( // 引导文案
                        "生成规则后，同来源通知将被自动静默（可在过滤详情页随时关闭/删除）。", // 说明
                        fontSize = 11.sp, // 字号
                        color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                    )
                    Spacer(Modifier.height(2.dp)) // 说明与动作之间的呼吸间距
                    TextButton( // 动作 1：静默此 App（按包名），全宽排列防挤压
                        onClick = { // 点击生成按包名规则
                            val dup = rules.any { it.packageName == rec.packageName && it.channelId.isBlank() && it.action == NotificationActionType.SILENCE } // 去重判断
                            if (dup) { // 已存在同规则
                                Toast.makeText(context, "已存在静默该应用的规则", Toast.LENGTH_SHORT).show() // 提示
                            } else { // 不存在则生成
                                scope.launch { // 异步写入
                                    ruleStore.add(NotificationRule(id = "", name = "静默 ${rec.appName}", packageName = rec.packageName, keywords = emptyList(), action = NotificationActionType.SILENCE)) // 生成按包名规则
                                    withContext(Dispatchers.Main) { Toast.makeText(context, "已静默「${rec.appName}」全部通知", Toast.LENGTH_SHORT).show() } // 主线程提示
                                }
                            }
                            silenceTarget = null // 关闭对话框
                        },
                        modifier = Modifier.fillMaxWidth() // 全宽（不再挤右下角）
                    ) {
                        Text( // 按钮文案（超长限 2 行省略，保持按钮高度可控）
                            "静默「${rec.appName}」全部通知", // 文案
                            maxLines = 2, // 最多 2 行
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis // 溢出省略
                        )
                    }
                    if (rec.channelId.isNotBlank()) { // 有渠道才显示渠道级选项
                        TextButton( // 动作 2：静默此渠道（按包名+渠道），全宽排列
                            onClick = { // 点击生成按渠道规则
                                val dup = rules.any { it.packageName == rec.packageName && it.channelId == rec.channelId && it.action == NotificationActionType.SILENCE } // 去重判断
                                if (dup) { // 已存在同规则
                                    Toast.makeText(context, "已存在静默该渠道的规则", Toast.LENGTH_SHORT).show() // 提示
                                } else { // 不存在则生成
                                    val chName = rec.channelName.ifBlank { rec.channelId } // 渠道显示名兜底
                                    scope.launch { // 异步写入
                                        ruleStore.add(NotificationRule(id = "", name = "静默 ${rec.appName} · $chName", packageName = rec.packageName, channelId = rec.channelId, keywords = emptyList(), action = NotificationActionType.SILENCE)) // 生成按渠道规则
                                        withContext(Dispatchers.Main) { Toast.makeText(context, "已静默「$chName」渠道", Toast.LENGTH_SHORT).show() } // 主线程提示
                                    }
                                }
                                silenceTarget = null // 关闭对话框
                            },
                            modifier = Modifier.fillMaxWidth() // 全宽（不再挤右下角）
                        ) {
                            Text( // 按钮文案（超长限 2 行省略）
                                "仅静默「${rec.channelName.ifBlank { rec.channelId }}」渠道", // 文案
                                maxLines = 2, // 最多 2 行
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis // 溢出省略
                            )
                        }
                    }
                }
            },
            confirmButton = { // 底部按钮：仅保留取消（动作已上移内容区）
                TextButton(onClick = { silenceTarget = null }) { Text("取消") } // 关闭
            }
        )
    }

    Scaffold( // 骨架
        topBar = { // 顶部栏
            TopAppBar( // 顶部应用栏
                title = { Text("拦截记录") }, // 标题（§5.46 新增页）
                navigationIcon = { // 返回按钮
                    IconButton(onClick = onBack) { // 点击触发返回
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") // 返回箭头
                    }
                },
                actions = { // 操作区
                    if (records.isNotEmpty()) { // 有历史才显示清空
                        IconButton(onClick = { showClearDialog = true }) { // 点击弹对话框
                            Icon(Icons.Filled.DeleteOutline, contentDescription = "清空历史") // 删除图标
                        }
                    }
                }
            )
        }
    ) { inner -> // 内容区
        Column( // 全页滚动容器
            Modifier
                .fillMaxSize() // 填满
                .padding(inner) // 消化顶栏占位
                .verticalScroll(rememberScrollState()) // 滚动
                .padding(bottom = 20.dp) // 底部留白
        ) {
            // ---- ① 顶部统计：累计拦截大数字 ----
            Column( // 统计列
                Modifier.fillMaxWidth().padding(top = 12.dp), // 顶部间距
                horizontalAlignment = Alignment.CenterHorizontally // 水平居中
            ) {
                Text( // 累计拦截大数字（唯一统计口径）
                    totalBlocked.toString(), // 数值
                    fontSize = 42.sp, // 大字号
                    fontWeight = FontWeight.ExtraBold, // 特粗体
                    color = MaterialTheme.colorScheme.primary // 主色
                )
                Text( // 标签
                    "累计拦截", // 文案
                    fontSize = 12.sp, // 字号
                    color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                )
            }

            // ---- ② 7 天拦截趋势 ----
            if (records.isNotEmpty()) { // 有历史才显示图表
                Spacer(Modifier.height(12.dp)) // 间距
                WeekTrendChart(history.dailyBlocked7d(), title = "最近 7 天拦截趋势") // 复用趋势图
            }

            Spacer(Modifier.height(16.dp)) // 间距

            // ---- ③ 最近通知区（§5.45：拦截+放行统一展示，放行可一键静默反推规则） ----
            Text( // 区标题
                "最近通知（${records.size}）", // 文案（含数量）
                fontSize = 11.sp, // 字号
                fontWeight = FontWeight.SemiBold, // 半粗体
                color = MaterialTheme.colorScheme.onSurfaceVariant, // 次要色
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp) // 内边距
            )
            if (records.isEmpty()) { // 无历史空态
                Text( // 空态提示
                    "暂无通知记录\n开启通知管理后，到达的通知会自动记录（可对骚扰来源一键静默）", // 说明文案
                    fontSize = 12.sp, // 字号
                    color = MaterialTheme.colorScheme.outline, // 描边色
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp) // 内边距
                )
            } else { // 有历史
                records.take(100).forEach { rec -> // 最多展示 100 条（内存最多 1000，页面不无限堆叠）
                    HistoryCard(rec, onSilence = { silenceTarget = rec }) // 单条通知卡片（含静默按钮）
                }
            }
        }
    }
}

/**
 * 单条通知历史卡片：应用名 + 标题 + 动作徽章 + 相对时间 + 静默按钮（§5.45）。
 */
@Composable // 标记为 Composable
private fun HistoryCard(rec: NotificationRecord, onSilence: () -> Unit) { // 通知历史卡片（含静默按钮）
    Surface( // 卡片容器
        shape = RoundedCornerShape(12.dp), // 圆角
        color = MaterialTheme.colorScheme.surface, // 表面色
        tonalElevation = 1.dp, // 轻微 tonal
        modifier = Modifier // 修饰符链
            .fillMaxWidth() // 占满
            .padding(horizontal = 14.dp, vertical = 4.dp) // 卡片间留白
    ) {
        Row( // 横向布局
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp), // 内边距
            verticalAlignment = Alignment.CenterVertically // 垂直居中
        ) {
            Box( // 应用首字圆形徽章
                Modifier.size(32.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), // 圆形背景
                contentAlignment = Alignment.Center // 居中
            ) {
                Text( // 首字
                    rec.appName.take(1).ifBlank { "?" }, // 应用名首字兜底
                    fontSize = 14.sp, // 字号
                    fontWeight = FontWeight.Bold, // 加粗
                    color = MaterialTheme.colorScheme.onPrimaryContainer // 前景色
                )
            }
            Spacer(Modifier.width(10.dp)) // 间距
            Column(Modifier.weight(1f)) { // 文本列
                Text( // 第一行：应用名 + 标题
                    buildString { // 组合文案
                        append(rec.appName) // 应用名
                        if (rec.title.isNotBlank()) { // 有标题
                            append("：") // 分隔
                            append(rec.title) // 标题（仅本地展示，绝不上传）
                        }
                    },
                    fontSize = 12.sp, // 字号
                    maxLines = 1, // 单行
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis // 溢出省略
                )
                Text( // 第二行：渠道 + 动作 + 时间
                    buildString { // 组合文案
                        if (rec.channelName.isNotBlank()) { // 有渠道名
                            append(rec.channelName) // 渠道名
                            append(" · ") // 分隔
                        }
                        append(when (rec.action) { // 动作文案映射
                            NotificationStore.ACTION_SILENCED -> "已静默" // 静默
                            NotificationStore.ACTION_DISMISSED -> "已清除" // 清除
                            NotificationStore.ACTION_LOGGED -> "仅记录" // 记录
                            NotificationStore.ACTION_ADVICE -> "渠道建议" // 建议
                            else -> "放行" // 放行兜底
                        })
                        append(" · ") // 分隔
                        append(relativeTime(rec.timestamp)) // 相对时间
                    },
                    fontSize = 10.sp, // 字号
                    color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                )
            }
            IconButton( // 静默按钮（§5.45：一键反推规则）
                onClick = onSilence // 点击弹出静默对话框
            ) {
                Icon( // 图标
                    Icons.Filled.NotificationsOff, // 静默图标
                    contentDescription = "静默此来源", // 描述
                    tint = MaterialTheme.colorScheme.onSurfaceVariant, // 次要色
                    modifier = Modifier.size(18.dp) // 尺寸
                )
            }
        }
    }
}
