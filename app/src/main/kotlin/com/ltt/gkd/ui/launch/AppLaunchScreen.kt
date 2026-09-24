package com.ltt.gkd.ui.launch // 包声明：应用打开记录 UI 所在的包

import androidx.compose.foundation.background // 导入背景修饰符（状态徽章用）
import androidx.compose.foundation.layout.Arrangement // 导入排列方向
import androidx.compose.foundation.layout.Box // 导入 Box 容器
import androidx.compose.foundation.layout.Column // 导入纵向容器
import androidx.compose.foundation.layout.Row // 导入横向容器
import androidx.compose.foundation.layout.Spacer // 导入占位
import androidx.compose.foundation.layout.fillMaxSize // 导入填满尺寸
import androidx.compose.foundation.layout.fillMaxWidth // 导入填满宽度
import androidx.compose.foundation.layout.height // 导入高度
import androidx.compose.foundation.layout.padding // 导入内边距
import androidx.compose.foundation.layout.size // 导入尺寸
import androidx.compose.foundation.layout.width // 导入宽度
import androidx.compose.foundation.lazy.LazyColumn // 导入懒加载列表
import androidx.compose.foundation.lazy.items // 导入 items 函数
import androidx.compose.foundation.shape.RoundedCornerShape // 导入圆角 Shape
import androidx.compose.material.icons.Icons // 导入图标集合
import androidx.compose.material.icons.automirrored.filled.ArrowBack // 导入返回箭头
import androidx.compose.material.icons.filled.DeleteOutline // 导入删除图标
import androidx.compose.material3.AlertDialog // 导入对话框
import androidx.compose.material3.ExperimentalMaterial3Api // 导入实验性 Material3 API
import androidx.compose.material3.Icon // 导入图标组件
import androidx.compose.material3.IconButton // 导入图标按钮
import androidx.compose.material3.MaterialTheme // 导入主题
import androidx.compose.material3.Scaffold // 导入骨架
import androidx.compose.material3.Surface // 导入 Surface 容器
import androidx.compose.material3.Text // 导入文本
import androidx.compose.material3.TextButton // 导入文本按钮
import androidx.compose.material3.TopAppBar // 导入顶部栏
import androidx.compose.runtime.Composable // 导入 Composable 注解
import androidx.compose.runtime.collectAsState // 导入 collectAsState
import androidx.compose.runtime.getValue // 导入 getValue 委托
import androidx.compose.runtime.mutableStateOf // 导入可变状态
import androidx.compose.runtime.remember // 导入 remember
import androidx.compose.runtime.setValue // 导入 setValue
import androidx.compose.ui.Alignment // 导入对齐
import androidx.compose.ui.Modifier // 导入 Modifier
import androidx.compose.ui.graphics.Color // 导入颜色
import androidx.compose.ui.text.font.FontWeight // 导入字体粗细
import androidx.compose.ui.text.style.TextOverflow // 导入文本溢出样式（原因文本省略）
import androidx.compose.ui.unit.dp // 导入 dp
import androidx.compose.ui.unit.sp // 导入 sp
import com.ltt.gkd.data.launch.AppLaunchRecord // 导入打开记录数据类
import com.ltt.gkd.data.launch.AppLaunchStore // 导入打开记录存储
import java.text.SimpleDateFormat // 导入日期格式化
import java.util.Date // 导入日期
import java.util.Locale // 导入区域设置

/**
 * 应用打开记录页。
 *
 * 展示每个应用被切到前台的记录，以及本次打开期间小狐的处理结果：
 * - 已跳过：成功跳过了广告（主色徽章）
 * - 未跳过：有专属规则但未跳过（红色徽章）
 * - 无广告：无专属规则（灰色徽章）
 *
 * @param launchHistory 应用打开记录存储，提供记录流与清空能力。
 * @param onBack 点击返回按钮回调。
 */
@OptIn(ExperimentalMaterial3Api::class) // 启用实验性 Material3 API
@Composable // 标记为 Composable
fun AppLaunchScreen( // 应用打开记录主组件
    launchHistory: AppLaunchStore, // 打开记录存储
    onBack: () -> Unit // 返回回调
) {
    val records by launchHistory.records.collectAsState(initial = emptyList()) // 收集记录流
    var showClearDialog by remember { mutableStateOf(false) } // 是否显示清空对话框

    if (showClearDialog) { // 显示清空确认对话框
        AlertDialog( // 对话框
            onDismissRequest = { showClearDialog = false }, // 点击外部关闭
            title = { Text("清空应用打开记录") }, // 标题
            text = { Text("将清空全部打开记录，确定继续吗？") }, // 内容
            confirmButton = { // 确认按钮
                TextButton(onClick = { // 点击清空
                    launchHistory.clear() // 清空记录
                    showClearDialog = false // 关闭对话框
                }) { Text("清空") } // 文案
            },
            dismissButton = { // 取消按钮
                TextButton(onClick = { showClearDialog = false }) { Text("取消") } // 关闭
            }
        )
    }

    Scaffold( // 骨架
        topBar = { // 顶部栏
            TopAppBar( // 顶部应用栏
                title = { Text("应用打开记录") }, // 标题
                navigationIcon = { // 返回按钮
                    IconButton(onClick = onBack) { // 点击返回
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") // 返回箭头
                    }
                },
                actions = { // 操作区
                    if (records.isNotEmpty()) { // 有记录才显示清空
                        IconButton(onClick = { showClearDialog = true }) { // 点击弹对话框
                            Icon(Icons.Filled.DeleteOutline, contentDescription = "清空记录") // 删除图标
                        }
                    }
                }
            )
        }
    ) { inner -> // 内容区
        if (records.isEmpty()) { // 无记录
            Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) { // 居中容器
                Text( // 空态提示
                    "暂无记录\n打开任意应用后自动记录", // 文案
                    color = MaterialTheme.colorScheme.outline, // 灰色
                    fontSize = 13.sp, // 字号
                    lineHeight = 20.sp // 行高
                )
            }
        } else { // 有记录
            LazyColumn( // 懒加载列表
                Modifier.fillMaxSize().padding(inner).padding(horizontal = 14.dp, vertical = 10.dp), // 内边距
                verticalArrangement = Arrangement.spacedBy(8.dp) // 项间距
            ) {
                items(records, key = { "${it.packageName}_${it.timestamp}" }) { rec -> // 逐条渲染
                    LaunchRecordRow(rec) // 单条记录行
                }
            }
        }
    }
}

/**
 * 单条打开记录行：应用名 + 状态徽章 + 时间 + 包名。
 *
 * @param rec 打开记录。
 */
@Composable // 标记为 Composable
private fun LaunchRecordRow(rec: AppLaunchRecord) { // 单条记录行组件
    Surface( // 卡片容器
        modifier = Modifier.fillMaxWidth(), // 占满宽度
        shape = RoundedCornerShape(12.dp), // 圆角
        color = MaterialTheme.colorScheme.surface // 背景色
    ) {
        Row( // 横向布局
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), // 内边距
            verticalAlignment = Alignment.CenterVertically // 垂直居中
        ) {
            Column(Modifier.weight(1f)) { // 左侧信息列
                Row(verticalAlignment = Alignment.CenterVertically) { // 名称 + 状态徽章行
                    Text( // 应用名
                        rec.appName, // 名称
                        fontSize = 14.sp, // 字号
                        fontWeight = FontWeight.SemiBold, // 半粗体
                        modifier = Modifier.weight(1f, fill = false) // 不强制填满
                    )
                    Spacer(Modifier.width(8.dp)) // 与徽章间距
                    StatusBadge(rec.status) // 状态徽章
                }
                Spacer(Modifier.height(4.dp)) // 间距
                Row( // 包名 + 时间行
                    Modifier.fillMaxWidth(), // 占满
                    horizontalArrangement = Arrangement.spacedBy(10.dp) // 间距
                ) {
                    Text( // 包名
                        rec.packageName, // 包名
                        fontSize = 11.sp, // 字号
                        color = MaterialTheme.colorScheme.onSurfaceVariant, // 次要色
                        modifier = Modifier.weight(1f, fill = false) // 不强制填满
                    )
                    Text( // 时间
                        formatTime(rec.timestamp), // 格式化时间
                        fontSize = 11.sp, // 字号
                        color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                    )
                }
                // §5.38 C1：未跳过时展示原因，让"有广告没跳过"vs"没广告"可区分、可排查
                if (rec.status == AppLaunchStore.STATUS_NOT_SKIPPED && !rec.reason.isNullOrBlank()) { // 未跳过且有原因
                    Spacer(Modifier.height(3.dp)) // 间距
                    Text( // 原因文本
                        "原因：${rec.reason}", // 原因文案
                        fontSize = 11.sp, // 字号
                        color = MaterialTheme.colorScheme.error, // 错误色（与未跳过徽章一致）
                        maxLines = 2, // 最多两行
                        overflow = TextOverflow.Ellipsis // 超出省略
                    )
                }
            }
        }
    }
}

/**
 * 状态徽章：不同处理结果对应不同中文文案与颜色。
 *
 * @param status 状态字符串（取 [AppLaunchStore] 伴生对象常量）。
 */
@Composable // 标记为 Composable
private fun StatusBadge(status: String) { // 状态徽章组件
    val label = statusLabel(status) // 取中文文案
    val fg = statusColor(status) // 取前景色
    val bg = statusColor(status).copy(alpha = 0.12f) // 背景用同色低透明度
    Text( // 徽章文本
        label, // 文案
        fontSize = 10.sp, // 字号
        fontWeight = FontWeight.SemiBold, // 半粗体
        color = fg, // 前景色
        modifier = Modifier // 修饰符链
            .background(bg, RoundedCornerShape(8.dp)) // 圆角背景
            .padding(horizontal = 7.dp, vertical = 3.dp) // 内边距
    )
}

/** 状态 → 中文文案映射。 */
private fun statusLabel(status: String): String = when (status) { // 按状态返回中文
    AppLaunchStore.STATUS_SKIPPED -> "跳过" // 已跳过
    AppLaunchStore.STATUS_NOT_SKIPPED -> "未跳过" // 未跳过
    else -> "无广告" // 无广告
}

/** 状态 → 颜色映射：跳过用主色，未跳过用错误色，无广告用描边灰。 */
@Composable // 标记为 Composable（内部访问 MaterialTheme.colorScheme）
private fun statusColor(status: String): Color = when (status) { // 按状态返回颜色
    AppLaunchStore.STATUS_SKIPPED -> MaterialTheme.colorScheme.primary // 主色
    AppLaunchStore.STATUS_NOT_SKIPPED -> MaterialTheme.colorScheme.error // 错误色
    else -> MaterialTheme.colorScheme.outline // 灰色
}

/** 时间戳格式化为 "MM-dd HH:mm"。 */
private fun formatTime(timestamp: Long): String = // 时间格式化函数
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp)) // 格式化