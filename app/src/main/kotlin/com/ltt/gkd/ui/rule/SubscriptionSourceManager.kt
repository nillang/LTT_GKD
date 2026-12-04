package com.ltt.gkd.ui.rule

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ltt.gkd.data.subscription.SourceType
import com.ltt.gkd.data.subscription.SubscriptionSource

// 订阅源管理区（2026-12-04 自 RulesScreen.kt 拆出，行为不变）

/**
 * 订阅源管理区：列出所有订阅源，支持整源启用/禁用、单源同步、删除，以及"全部同步"。
 *
 * @param sources 订阅源列表。
 * @param syncingAll 是否正在"全部同步"。
 * @param syncingId 正在单独同步的源 ID（null 表示无）。
 * @param onSyncAll "全部同步"回调。
 * @param onSyncSource 单源同步回调。
 * @param onToggleSource 源启用/禁用回调。
 * @param onDeleteSource 删除源回调。
 */
@Composable // 标记为 Composable
internal fun SubscriptionSourceManager( // 订阅源管理区
    sources: List<SubscriptionSource>, // 源列表
    syncingAll: Boolean, // 全部同步中
    syncingId: String?, // 单源同步中的 ID
    onSyncAll: () -> Unit, // 全部同步回调
    onSyncSource: (SubscriptionSource) -> Unit, // 单源同步回调
    onToggleSource: (SubscriptionSource, Boolean) -> Unit, // 启用/禁用回调
    onDeleteSource: (SubscriptionSource) -> Unit // 删除回调
) {
    val busy = syncingAll || syncingId != null // 是否有同步进行中
    Surface( // 卡片容器
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp), // 占满 + 内边距
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface // 背景色
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { // 内容列
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { // 头部行
                Icon( // 订阅图标
                    Icons.Filled.CloudDownload, contentDescription = null, // 云下载图标
                    tint = MaterialTheme.colorScheme.primary, // 主色
                    modifier = Modifier.size(18.dp) // 尺寸
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "订阅源 (${sources.size})", // 文案带数量
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold, // 半粗体
                    modifier = Modifier.weight(1f) // 占满剩余
                )
                TextButton( // 全部同步按钮
                    onClick = onSyncAll, // 点击回调
                    enabled = !busy && sources.any { it.enabled } // 空闲且有启用源才可点
                ) {
                    if (syncingAll) { // 同步中显示加载圈
                        androidx.compose.material3.CircularProgressIndicator( // 加载圈
                            modifier = Modifier.size(14.dp), strokeWidth = 2.dp) // 尺寸与线宽
                    } else { // 否则显示文案
                        Text("全部同步", fontSize = 12.sp)
                    }
                }
            }
            if (sources.isEmpty()) { // 无源
                Text( // 引导文案
                    "还没有订阅源，点右下角 + 添加（Gist 链接/ID 或任意 RuleSet JSON 链接）", // 提示
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            } else { // 有源：可滚动列表（限高，避免挤占规则列表空间）
                Column( // 源列表容器
                    Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()), // 限高 + 滚动
                    verticalArrangement = Arrangement.spacedBy(6.dp) // 项间距
                ) {
                    sources.forEach { s -> // 遍历每个源
                        Row( // 源行
                            Modifier.fillMaxWidth() // 占满
                                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)) // 背景
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) { // 文本列
                                Row(verticalAlignment = Alignment.CenterVertically) { // 名称 + 类型徽章
                                    Text( // 源名称
                                        s.name, // 名称
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold, // 半粗体
                                        maxLines = 1, // 单行
                                        modifier = Modifier.weight(1f, fill = false) // 不强制填满
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text( // 类型徽章
                                        if (s.type == SourceType.GIST) "Gist" else "链接", // 类型文案
                                        fontSize = 9.sp, // 极小字号
                                        color = MaterialTheme.colorScheme.primary, // 主色
                                        modifier = Modifier.background( // 圆角背景
                                            MaterialTheme.colorScheme.surface, RoundedCornerShape(6.dp)
                                        ).padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                                Text( // 链接
                                    s.url, // URL
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, // 单行
                                    overflow = TextOverflow.Ellipsis // 省略号
                                )
                                Text( // 同步状态
                                    when { // 按状态分支
                                        s.lastError.isNotEmpty() -> "同步失败：${s.lastError}" // 失败信息
                                        s.lastSyncAt > 0L -> "已同步 ${s.lastRuleCount} 条规则" // 成功信息
                                        else -> "尚未同步" // 未同步
                                    },
                                    fontSize = 10.sp,
                                    maxLines = 1, // 单行
                                    color = if (s.lastError.isNotEmpty()) MaterialTheme.colorScheme.error // 失败用错误色
                                    else MaterialTheme.colorScheme.onSurfaceVariant // 否则次要色
                                )
                            }
                            IconButton( // 单源同步按钮
                                onClick = { onSyncSource(s) }, // 点击同步
                                enabled = !busy, // 空闲才可点
                                modifier = Modifier.size(32.dp) // 按钮尺寸
                            ) {
                                if (syncingId == s.id) { // 该源同步中
                                    androidx.compose.material3.CircularProgressIndicator( // 加载圈
                                        modifier = Modifier.size(14.dp), strokeWidth = 2.dp) // 尺寸与线宽
                                } else { // 否则刷新图标
                                    Icon( // 刷新图标
                                        Icons.Filled.Refresh, contentDescription = "同步", // 无障碍描述
                                        tint = MaterialTheme.colorScheme.outline, // 灰色
                                        modifier = Modifier.size(18.dp) // 图标尺寸
                                    )
                                }
                            }
                            IconButton( // 删除按钮
                                onClick = { onDeleteSource(s) }, // 点击删除
                                modifier = Modifier.size(32.dp) // 按钮尺寸
                            ) {
                                Icon( // 删除图标
                                    Icons.Filled.Delete, contentDescription = "删除", // 无障碍描述
                                    tint = MaterialTheme.colorScheme.outline, // 灰色
                                    modifier = Modifier.size(18.dp) // 图标尺寸
                                )
                            }
                            Switch( // 启用开关
                                checked = s.enabled, // 当前状态
                                onCheckedChange = { onToggleSource(s, it) } // 切换回调
                            )
                        }
                    }
                }
            }
        }
    }
}
