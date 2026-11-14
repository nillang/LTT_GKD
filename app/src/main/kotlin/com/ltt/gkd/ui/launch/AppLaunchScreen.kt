package com.ltt.gkd.ui.launch

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.SkipNext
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ltt.gkd.data.app.WhitelistStore
import com.ltt.gkd.data.launch.AppLaunchRecord
import com.ltt.gkd.data.launch.AppLaunchStore
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 应用打开记录页。
 *
 * 展示每个应用被切到前台的记录，以及本次打开期间小狐的处理结果：
 * - 已跳过：成功跳过了广告（主色徽章）
 * - 未跳过：有专属规则但未跳过（红色徽章）
 * - 无广告：无专属规则（灰色徽章）
 * - 白名单：应用在白名单内，本次未参与跳过（§5.63，行尾提供「加入跳过」快捷按钮）
 *
 * @param launchHistory 应用打开记录存储，提供记录流与清空能力。
 * @param whitelist 应用白名单存储（§5.63：快捷按钮直接移出白名单 = 加入跳过名单）。
 * @param onBack 点击返回按钮回调。
 */
@OptIn(ExperimentalMaterial3Api::class) // 启用实验性 Material3 API
@Composable // 标记为 Composable
fun AppLaunchScreen( // 应用打开记录主组件
    launchHistory: AppLaunchStore, // 打开记录存储
    whitelist: WhitelistStore, // 白名单存储（快捷加入跳过）
    onBack: () -> Unit // 返回回调
) {
    val vm = remember(launchHistory) { AppLaunchViewModel(launchHistory) } // R-M10：状态/动作由 ViewModel 承担
    val records by vm.records.collectAsState() // 收集记录流
    val whitelistSet by whitelist.whitelist.collectAsState() // 当前白名单集合（快捷操作后实时刷新按钮）
    val scope = rememberCoroutineScope() // 快捷操作协程作用域
    val context = LocalContext.current // Toast 用上下文
    var showClearDialog by remember { mutableStateOf(false) } // 是否显示清空对话框

    if (showClearDialog) { // 显示清空确认对话框
        AlertDialog( // 对话框
            onDismissRequest = { showClearDialog = false }, // 点击外部关闭
            title = { Text("清空应用打开记录") },
            text = { Text("将清空全部打开记录，确定继续吗？") }, // 内容
            confirmButton = { // 确认按钮
                TextButton(onClick = { // 点击清空
                    vm.clearRecords() // 清空记录（经 ViewModel）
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
                title = { Text("应用打开记录") },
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
                    "暂无记录\n打开任意应用后自动记录",
                    color = MaterialTheme.colorScheme.outline, // 灰色
                    fontSize = 13.sp,
                    lineHeight = 20.sp // 行高
                )
            }
        } else { // 有记录
            LazyColumn( // 懒加载列表
                Modifier.fillMaxSize().padding(inner).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp) // 项间距
            ) {
                items(records, key = { "${it.packageName}_${it.timestamp}" }) { rec -> // 逐条渲染
                    LaunchRecordRow( // 单条记录行
                        rec = rec, // 记录数据
                        whitelisted = rec.packageName in whitelistSet, // 当前是否仍在白名单（实时）
                        onAddToSkip = { // §5.63：一键移出白名单 = 加入跳过名单
                            scope.launch { // 异步写白名单（DataStore）
                                whitelist.remove(rec.packageName) // 移出白名单，后续打开即参与跳过
                                Toast.makeText( // 明确结果反馈，避免"点了没反应"
                                    context, // 上下文
                                    "已将「${rec.appName}」加入跳过名单，下次打开生效", // 提示文案
                                    Toast.LENGTH_SHORT // 短提示
                                ).show()
                            }
                        }
                    )
                }
            }
        }
    }
}

/**
 * 单条打开记录行：应用名 + 状态徽章 + 时间 + 包名；白名单应用附「加入跳过」快捷按钮。
 *
 * @param rec 打开记录。
 * @param whitelisted 该应用当前是否仍在白名单（决定快捷按钮是否展示）。
 * @param onAddToSkip 点击「加入跳过」回调（移出白名单）。
 */
@Composable // 标记为 Composable
private fun LaunchRecordRow( // 单条记录行组件
    rec: AppLaunchRecord, // 记录数据
    whitelisted: Boolean, // 当前是否仍在白名单
    onAddToSkip: () -> Unit // 加入跳过回调
) {
    Surface( // 卡片容器
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface // 背景色
    ) {
        Row( // 横向布局
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) { // 左侧信息列
                Row(verticalAlignment = Alignment.CenterVertically) { // 名称 + 状态徽章行
                    Text( // 应用名
                        rec.appName, // 名称
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold, // 半粗体
                        modifier = Modifier.weight(1f, fill = false) // 不强制填满
                    )
                    Spacer(Modifier.width(8.dp)) // 与徽章间距
                    StatusBadge(rec.status) // 状态徽章
                    if (rec.classifierVersion < AppLaunchStore.CLASSIFIER_VERSION) { // 历史记录沿用旧口径
                        Spacer(Modifier.width(4.dp)) // 与口径标记间距
                        Text( // 旧口径标记
                            "旧口径",
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.outline, // 灰色
                            modifier = Modifier // 修饰符链
                                .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.08f), RoundedCornerShape(6.dp)) // 浅灰底
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row( // 包名 + 时间行
                    Modifier.fillMaxWidth(), // 占满
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text( // 包名
                        rec.packageName, // 包名
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f, fill = false) // 不强制填满
                    )
                    Text( // 时间
                        formatTime(rec.timestamp), // 格式化时间
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // §5.38 C1：未跳过/无法判断时展示原因，让"有广告没跳过"vs"无广告"vs"无法判断"可区分、可排查
                if ((rec.status == AppLaunchStore.STATUS_NOT_SKIPPED || rec.status == AppLaunchStore.STATUS_UNKNOWN) &&
                    !rec.reason.isNullOrBlank()
                ) { // 有可展示原因
                    Spacer(Modifier.height(3.dp))
                    Text( // 原因文本
                        "原因：${rec.reason}", // 原因文案
                        fontSize = 11.sp,
                        color = if (rec.status == AppLaunchStore.STATUS_NOT_SKIPPED) {
                            MaterialTheme.colorScheme.error // 未跳过用错误色
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant // 无法判断用次要色
                        },
                        maxLines = 2, // 最多两行
                        overflow = TextOverflow.Ellipsis // 超出省略
                    )
                }
            }
            // §5.63：白名单应用一键加入跳过——不必再去应用列表逐个搜索
            if (whitelisted) { // 仅当前仍在白名单时展示（点击后随白名单流自动消失）
                TextButton( // 行尾小型文本按钮
                    onClick = onAddToSkip, // 移出白名单
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp) // 收紧内边距，避免撑高行
                ) {
                    Icon( // 跳过语义图标
                        Icons.Filled.SkipNext, // 跳过图标
                        contentDescription = null, // 文案已表达语义
                        modifier = Modifier.size(16.dp) // 小图标
                    )
                    Spacer(Modifier.width(2.dp)) // 图标与文字间距
                    Text("加入跳过", fontSize = 11.sp) // 按钮文案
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
        label,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold, // 半粗体
        color = fg,
        modifier = Modifier // 修饰符链
            .background(bg, RoundedCornerShape(8.dp)) // 圆角背景
            .padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

/** 状态 → 中文文案映射。 */
private fun statusLabel(status: String): String = when (status) { // 按状态返回中文
    AppLaunchStore.STATUS_SKIPPED -> "跳过" // 已跳过
    AppLaunchStore.STATUS_NOT_SKIPPED -> "未跳过" // 有广告特征但未跳过
    AppLaunchStore.STATUS_NO_AD_CONFIRMED -> "无广告" // 确认无广告
    AppLaunchStore.STATUS_UNKNOWN -> "无法判断" // 无规则/控件树为空
    AppLaunchStore.STATUS_UNDETERMINED -> "待定" // 尚未写入结论
    AppLaunchStore.STATUS_WHITELISTED -> "白名单" // 白名单内未参与跳过（§5.63）
    AppLaunchStore.STATUS_NO_AD -> "无广告(旧)" // 旧口径历史记录
    else -> status // 未知状态原样展示
}

/** 状态 → 颜色映射：跳过用主色，未跳过用错误色，无法判断用第三色，白名单/其余用描边灰。 */
@Composable // 标记为 Composable（内部访问 MaterialTheme.colorScheme）
private fun statusColor(status: String): Color = when (status) { // 按状态返回颜色
    AppLaunchStore.STATUS_SKIPPED -> MaterialTheme.colorScheme.primary // 主色
    AppLaunchStore.STATUS_NOT_SKIPPED -> MaterialTheme.colorScheme.error // 错误色
    AppLaunchStore.STATUS_UNKNOWN -> MaterialTheme.colorScheme.tertiary // 无法判断
    AppLaunchStore.STATUS_WHITELISTED -> MaterialTheme.colorScheme.secondary // 白名单：次要色（区别于"无广告"灰）
    else -> MaterialTheme.colorScheme.outline // 灰色
}

/** 时间戳格式化为 "MM-dd HH:mm"。 */
private fun formatTime(timestamp: Long): String = // 时间格式化函数
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp)) // 格式化
