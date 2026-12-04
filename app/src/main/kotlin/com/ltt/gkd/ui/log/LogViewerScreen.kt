package com.ltt.gkd.ui.log

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.ltt.gkd.diagnostics.DiagnosticsExporter
import com.ltt.gkd.ui.components.FoxRow
import com.ltt.gkd.ui.components.FoxTrailing
import com.ltt.gkd.util.Logger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 日志查看页（v5）。
 *
 * 顶部 TopAppBar 带返回 + 清空 + 导出。
 * 上半区：实时内存缓冲（最近 1000 条），按级别着色，可滚动。
 * 下半区：历史日志文件列表（按天滚动，7 天自动清理）。
 * 底部：刷新 + 导出最新按钮。
 * 进入页面后每 2 秒自动刷新内存缓冲。
 */
@OptIn(ExperimentalMaterial3Api::class) // 启用实验性 API
@Composable // 标记为 Composable
fun LogViewerScreen() { // 日志查看主组件
    val ctx = LocalContext.current // 当前上下文
    var entries by remember { mutableStateOf(Logger.snapshot()) } // 实时日志快照
    var files by remember { mutableStateOf(Logger.listLogFiles(ctx)) } // 历史日志文件
    var showClearDialog by remember { mutableStateOf(false) } // 清空对话框状态
    var exporting by remember { mutableStateOf(false) } // 诊断包是否正在打包
    val scope = rememberCoroutineScope() // 页面级协程作用域
    val verbose by com.ltt.gkd.App.get().settings.logEnabled.collectAsState(initial = false) // 详细日志（2026-12-04 自设置页迁入）

    // 进入页面时立即刷新一次
    LaunchedEffect(Unit) { // 首次进入
        entries = Logger.snapshot() // 刷新日志
        files = Logger.listLogFiles(ctx) // 刷新文件
    }

    // ON_RESUME 时刷新（从设置页返回后能看到最新日志）
    val lifecycleOwner = LocalLifecycleOwner.current // 当前生命周期所有者
    DisposableEffect(lifecycleOwner) { // 生命周期副作用
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e -> // 事件观察者
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) { // ON_RESUME 时
                entries = Logger.snapshot() // 刷新日志
                files = Logger.listLogFiles(ctx) // 刷新文件
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer) // 注册观察者
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) } // 离开时移除
    }

    // 每 2 秒自动刷新内存缓冲（不刷文件列表，避免 IO 频繁）
    LaunchedEffect(Unit) { // 一次性副作用
        while (true) { // 死循环
            kotlinx.coroutines.delay(2000) // 延迟 2 秒
            entries = Logger.snapshot() // 刷新内存日志
        }
    }

    if (showClearDialog) { // 显示清空对话框
        AlertDialog( // 对话框
            onDismissRequest = { showClearDialog = false }, // 关闭即清空
            title = { Text("清空日志") },
            text = { Text("将清空内存缓冲和全部历史日志文件，确定继续吗？") }, // 内容
            confirmButton = { // 确认按钮
                TextButton(onClick = { // 点击清空
                    Logger.clear(ctx) // 清空日志
                    entries = Logger.snapshot() // 刷新内存
                    files = Logger.listLogFiles(ctx) // 刷新文件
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
                title = { Text("日志查看") },
                navigationIcon = { // 返回按钮
                    IconButton(onClick = { (ctx as? Activity)?.finish() }) { // 关闭 Activity
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") // 返回箭头
                    }
                },
                actions = { // 操作区
                    IconButton(onClick = { // 刷新按钮
                        entries = Logger.snapshot() // 刷新日志
                        files = Logger.listLogFiles(ctx) // 刷新文件
                    }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新") // 刷新图标
                    }
                    if (entries.isNotEmpty() || files.isNotEmpty()) { // 有日志才显示清空
                        IconButton(onClick = { showClearDialog = true }) { // 点击弹对话框
                            Icon(Icons.Filled.DeleteOutline, contentDescription = "清空日志") // 删除图标
                        }
                    }
                }
            )
        }
    ) { inner -> // 内容区
        Surface(modifier = Modifier.padding(inner).fillMaxSize()) { // Surface 容器
            Column(Modifier.fillMaxSize().padding(12.dp)) { // 纵向容器
                FoxRow( // 详细日志：只在排查问题时开启
                    title = "详细日志",
                    icon = Icons.Filled.BugReport,
                    iconTint = MaterialTheme.colorScheme.primary,
                    subtitle = "额外记录调试级日志，排查问题时开启；平时关闭更省电",
                    trailing = FoxTrailing.Toggle(verbose) { on ->
                        Logger.refresh(on) // 立即影响当前进程
                        scope.launch { com.ltt.gkd.App.get().settings.setLog(on) }
                    }
                )
                // ---- 实时缓冲 ----
                Text( // 实时缓冲标题
                    "实时缓冲（最近 ${entries.size} 条）", // 文案带数量
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.outline
                )
                LazyColumn( // 实时日志列表
                    Modifier.fillMaxWidth().weight(1f), // 占满并占剩余高度
                    verticalArrangement = Arrangement.spacedBy(2.dp) // 项间距
                ) {
                    items(entries, key = { it.seq }) { entry -> // 按序号作 key
                        val ts = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US) // 日期格式化
                            .format(Date(entry.timestamp)) // 格式化时间戳
                        Text( // 日志行
                            "$ts ${entry.level.tag} ${entry.message}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = when (entry.level) {
                                Logger.Level.E -> MaterialTheme.colorScheme.error // 错误红色
                                Logger.Level.W -> MaterialTheme.colorScheme.tertiary // 警告三级色
                                else -> MaterialTheme.colorScheme.onSurface // 普通文字色
                            }
                        )
                    }
                }

                // ---- 历史文件 ----
                Text( // 历史文件标题
                    "历史文件（${files.size} 个，按天滚动）", // 文案带数量
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 12.dp)
                )
                LazyColumn( // 历史文件列表
                    Modifier.fillMaxWidth().heightIn(max = 120.dp) // 占满宽度，限高 120
                ) {
                    items(files, key = { it.name }) { f -> // 按文件名作 key
                        Text( // 文件信息
                            "${f.name}  (${f.length() / 1024}KB)", // 文件名+大小
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                // ---- 底部操作 ----
                Row( // 底部按钮行
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button( // 刷新按钮
                        onClick = { // 点击刷新
                            entries = Logger.snapshot() // 刷新日志
                            files = Logger.listLogFiles(ctx) // 刷新文件
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("刷新") }
                    Button( // 导出按钮
                        onClick = { shareLatest(ctx, files) }, // 分享最新日志
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.IosShare, contentDescription = null) // 分享图标
                        Text("导出最新")
                    }
                    Button( // 诊断包按钮：日志 + 设备信息 + 监听健康一次打包
                        onClick = {
                            if (exporting) return@Button // 打包中防重复点击
                            exporting = true // 立即切到"打包中"状态
                            scope.launch { // 主线程协程：IO 读日志/打包，结束后回到主线程分享
                                val result = withContext(Dispatchers.IO) { // 读全量日志与压缩可能耗时数百毫秒
                                    runCatching { DiagnosticsExporter.export(ctx) }
                                }
                                result
                                    .onSuccess { zip -> shareFile(ctx, zip, "application/zip", "分享诊断包") }
                                    .onFailure {
                                        Logger.w("导出诊断包失败", it)
                                        Toast.makeText(ctx, "导出诊断包失败，请稍后重试", Toast.LENGTH_SHORT).show()
                                    }
                                exporting = false // 恢复按钮可用
                            }
                        },
                        enabled = !exporting, // 打包期间禁用
                        modifier = Modifier.weight(1f)
                    ) {
                        if (exporting) { // 进行中：进度指示 + 文案
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.size(6.dp))
                        }
                        Text(if (exporting) "打包中…" else "诊断包") // 文案随状态切换
                    }
                }
            }
        }
    }
}

/**
 * 通过 FileProvider 分享最新日志文件。
 * 调用系统分享面板，用户可选择保存或发送。
 */
private fun shareLatest(ctx: android.content.Context, files: List<File>) { // 分享最新日志
    val latest = files.lastOrNull() // 取最后一个
    if (latest == null) { // 没有历史日志文件时给出明确反馈，而不是静默无响应
        Toast.makeText(ctx, "暂无历史日志文件可导出", Toast.LENGTH_SHORT).show()
        return
    }
    shareFile(ctx, latest, "text/plain", "分享日志") // 复用统一分享逻辑
}

/** 通过 FileProvider 分享任意已暴露目录下的文件（日志或诊断包）。 */
private fun shareFile(ctx: android.content.Context, file: File, mime: String, title: String) {
    runCatching {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, "$title ${file.name}"))
    }.onFailure {
        Logger.w("分享文件失败：${file.name}", it) // 保留日志便于排查
        Toast.makeText(ctx, "无法打开分享面板，请稍后重试", Toast.LENGTH_SHORT).show() // 给出可见反馈
    }
}
