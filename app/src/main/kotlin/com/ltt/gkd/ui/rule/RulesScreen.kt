package com.ltt.gkd.ui.rule

import android.widget.Toast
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleGroup
import com.ltt.gkd.data.rule.RuleRepository
import com.ltt.gkd.data.rule.RuleSource
import com.ltt.gkd.data.subscription.SubscriptionStore
import com.ltt.gkd.data.subscription.SubscriptionSyncer
import com.ltt.gkd.data.subscription.SubscriptionUrls
import kotlinx.coroutines.launch

/**
 * 规则管理（UI v5 ③）：本地/订阅/内置三 Tab + 卡片开关 + 三点菜单 + FAB。
 *
 * @param repo 规则仓库，提供本地/订阅/内置规则流及增删读取能力。
 * @param settings 设置存储，用于读写规则启用/禁用集合。
 * @param onAddNew 点击"新增规则"FAB 回调，跳转规则编辑页新建。
 * @param onEditRule 点击规则卡片回调，参数为规则 ID，跳转编辑页修改。
 * @param subscriptions 订阅源存储（多源），订阅 Tab 的源管理（增删/开关/同步）依赖它。
 * @param onImport 选择导入文件回调，由调用方启动文件选择器。
 * @param onImportFromText 从粘贴的 RuleSet JSON 文本导入规则的回调。
 * @param onExport 选择导出文件回调，由调用方启动文件创建器。
 * @param onPreviewBuiltIn 预览内置规则文件回调，参数为文件名，返回文件内容或 null。
 */
@OptIn(ExperimentalMaterial3Api::class) // 启用实验性 Material3 API
@Composable // 标记为 Composable
fun RulesScreen( // 规则管理主组件
    repo: RuleRepository, // 规则仓库
    settings: SettingsStore, // 设置存储
    subscriptions: SubscriptionStore, // 订阅源存储（多源）
    onAddNew: () -> Unit, // 新增规则回调
    onEditRule: (String) -> Unit, // 编辑规则回调
    onImport: () -> Unit, // 导入回调
    onImportFromText: (String) -> Unit = {}, // 粘贴 JSON 代码导入回调
    onExport: () -> Unit, // 导出回调
    onPreviewBuiltIn: (String) -> String? // 预览内置规则回调
) {
    val scope = rememberCoroutineScope() // 协程作用域（订阅同步等页内操作）
    val context = LocalContext.current // 本地上下文，用于同步结果 Toast 提示
    val vm = remember(repo, settings, subscriptions) { RulesViewModel(repo, settings, subscriptions) } // R-M10：规则状态/动作
    DisposableEffect(vm) { onDispose { vm.close() } } // 页面销毁时取消 ViewModel 自建作用域
    val local by vm.localRules.collectAsState() // 本地规则列表
    val overrides by vm.overrides.collectAsState() // 被更高优先级来源覆盖的规则 ID
    val subscribed by vm.subscribedRules.collectAsState() // 订阅规则列表（已安装应用 + 通用兜底）
    val subscribedInactive by vm.subscribedInactive.collectAsState() // 未安装应用订阅规则列表（折叠展示）
    val builtIn by vm.builtInRules.collectAsState() // 内置规则列表
    val builtInGroups by vm.builtInGroups.collectAsState() // 内置规则合集分组（按合集展示）
    val disabledIds by vm.disabledRuleIds.collectAsState() // 已禁用 ID 集合
    val sources by vm.sources.collectAsState() // 订阅源列表（多源）
    // 订阅规则的 id -> 使用量映射：本地"已分享"规则据此联动显示社区使用量（同步后生效）
    val subscribedUsageById = remember(subscribed) { subscribed.associate { it.id to it.subscribers } } // id→使用量
    val syncer = remember { SubscriptionSyncer() } // 订阅同步器（无状态，可复用）

    var tabIndex by remember { mutableStateOf(0) } // 当前 Tab 索引
    var menuOpen by remember { mutableStateOf(false) } // 三点菜单展开状态
    var deleteTarget by remember { mutableStateOf<Rule?>(null) } // 待删除规则
    var preview by remember { mutableStateOf<Pair<String, String?>?>(null) } // 内置规则预览内容
    var syncingAll by remember { mutableStateOf(false) } // 全部同步中状态
    var syncingId by remember { mutableStateOf<String?>(null) } // 单源同步中的源 ID
    var inactiveExpanded by remember { mutableStateOf(false) } // 未安装应用折叠区展开状态
    var addSourceOpen by remember { mutableStateOf(false) } // 添加订阅源对话框展开状态
    var addName by remember { mutableStateOf("") } // 添加订阅源：名称输入
    var addUrl by remember { mutableStateOf("") } // 添加订阅源：链接输入
    var pasteOpen by remember { mutableStateOf(false) } // 粘贴导入对话框展开状态
    var pasteText by remember { mutableStateOf("") } // 粘贴导入的 JSON 文本
    var shareOpen by remember { mutableStateOf(false) } // 分享设置对话框（2026-12-04 自设置页迁入）

    LaunchedEffect(Unit) { vm.reload() } // 首次进入重新加载规则

    Scaffold( // 骨架
        topBar = { // 顶部栏
            TopAppBar( // 顶部应用栏
                title = { Text("规则管理") },
                actions = { // 操作区
                    // 三点菜单：导入/导出规则文件
                    Box { // 包裹菜单与触发按钮
                        IconButton(onClick = { menuOpen = true }) { // 点击打开菜单
                            Icon(Icons.Filled.MoreVert, contentDescription = "更多操作") // 三点图标
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) { // 下拉菜单
                            // 导入：从用户选择的 JSON 文件加载规则到本地
                            DropdownMenuItem( // 导入菜单项
                                text = { Text("导入规则") },
                                onClick = { menuOpen = false; onImport() }, // 关闭并触发导入
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null) } // 文件图标
                            )
                            // 粘贴导入：直接粘贴 RuleSet JSON 代码导入（与文件导入同格式）
                            DropdownMenuItem( // 粘贴导入菜单项
                                text = { Text("粘贴 JSON 导入") },
                                onClick = { menuOpen = false; pasteText = ""; pasteOpen = true }, // 关闭菜单并打开粘贴对话框
                                leadingIcon = { Icon(Icons.Filled.ContentPaste, null) } // 粘贴图标
                            )
                            // 导出：将本地规则打包为 JSON 写入用户选择的文件
                            DropdownMenuItem( // 导出菜单项
                                text = { Text("导出规则") },
                                onClick = { menuOpen = false; onExport() }, // 关闭并触发导出
                                leadingIcon = { Icon(Icons.Filled.CloudUpload, null) } // 上传图标
                            )
                            // 分享设置：上传到 Gist 所需的 GitHub Token / Gist ID
                            DropdownMenuItem(
                                text = { Text("分享设置") },
                                onClick = { menuOpen = false; shareOpen = true },
                                leadingIcon = { Icon(Icons.Filled.Share, null) }
                            )
                        }
                    }
                }
            )
        },
        floatingActionButton = { // 悬浮按钮（圆角方形）
            // FAB 随当前 Tab 切换：本地 Tab 显示新增规则，订阅 Tab 显示添加订阅源，内置 Tab 无 FAB
            when (tabIndex) { // 按 Tab 显示不同 FAB
                0 -> RoundedSquareFab( // 圆角方形 FAB
                    onClick = onAddNew, // 点击回调
                    contentDescription = "新增规则" // 无障碍描述
                )
                1 -> RoundedSquareFab( // 圆角方形 FAB
                    onClick = { // 点击添加
                        addName = "" // 清空名称
                        addUrl = "" // 清空链接
                        addSourceOpen = true // 打开添加对话框
                    },
                    contentDescription = "添加订阅源" // 无障碍描述
                )
            }
        }
    ) { inner -> // 内容区，inner 为顶部栏占位
        Column(Modifier.fillMaxSize().padding(inner)) { // 纵向容器消化内边距
            TabRow(selectedTabIndex = tabIndex) { // Tab 容器
                Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, // 本地 Tab
                    text = { Text("本地 (${local.size})") }) // 文案带数量
                Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, // 订阅 Tab
                    text = { Text("订阅 (${subscribed.size})") }) // 文案带数量
                Tab(selected = tabIndex == 2, onClick = { tabIndex = 2 }, // 内置 Tab
                    text = { Text("内置 (${builtIn.size})") }) // 文案带数量
            }

            when (tabIndex) { // 按 Tab 显示不同列表
                0 -> RuleListContent( // 本地规则列表
                    rules = local, // 规则
                    disabledIds = disabledIds, // 禁用集合
                    emptyHint = "暂无本地规则，点右下角 + 新建", // 空态提示
                    onToggle = { r, on -> scope.launch { settings.setRuleEnabled(r.id, on) } }, // 开关切换
                    onClick = { onEditRule(it.id) }, // 点击编辑
                    onDelete = { deleteTarget = it }, // 删除目标
                    uploadedUsageById = subscribedUsageById, // 已上传本地规则的社区使用量联动
                    overrides = overrides // 标注被订阅覆盖的本地规则
                )
                1 -> Column(Modifier.fillMaxSize()) { // 订阅 Tab：自动更新 + 源管理 + 订阅规则列表
                    SubscriptionAutoUpdateCard(settings) // 自动更新（2026-12-04 自设置页迁入）
                    SubscriptionSourceManager( // 订阅源管理区
                        sources = sources, // 源列表
                        syncingAll = syncingAll, // 全部同步中
                        syncingId = syncingId, // 单源同步中
                        onSyncAll = { // 全部同步
                            if (!syncingAll && sources.any { it.enabled }) { // 有空闲且有启用源
                                syncingAll = true // 标记同步中
                                scope.launch { // 异步执行
                                    val (ok, total) = syncer.syncAll(sources.filter { it.enabled }, subscriptions, repo) // 同步所有启用源
                                    syncingAll = false // 解除
                                    val msg = when { // 按结果生成提示文案
                                        ok == total && total > 0 -> "全部同步成功：$ok 个源" // 全部成功
                                        ok == 0 -> "同步失败，请检查网络与订阅链接" // 全部失败
                                        else -> "同步完成：成功 $ok / $total 个源" // 部分成功
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() // 主线程 Toast 提示结果
                                }
                            }
                        },
                        onSyncSource = { s -> // 单源同步
                            if (syncingId == null) { // 空闲时
                                syncingId = s.id // 标记该源同步中
                                scope.launch { // 异步执行
                                    val r = syncer.syncAndPersist(s, subscriptions, repo) // 同步并持久化
                                    syncingId = null // 解除
                                    val msg = if (r.success) "同步成功：${r.ruleCount} 条规则" else "同步失败：${r.error}" // 结果文案
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() // 主线程 Toast 提示结果
                                }
                            }
                        },
                        onToggleSource = { s, on -> vm.setSourceEnabled(s.id, on) }, // 启用/禁用源
                        onDeleteSource = { s -> vm.deleteSource(s.id) } // 删除源（源记录+落地文件+重新合并）
                    )
                    Box(Modifier.weight(1f)) { // 订阅规则列表占据剩余空间
                        RuleListContent( // 订阅规则列表
                            rules = subscribed, // 规则
                            disabledIds = disabledIds, // 禁用集合
                            emptyHint = "暂无订阅规则，添加订阅源后自动同步", // 空态提示
                            onToggle = { r, on -> vm.setRuleEnabled(r.id, on) }, // 开关切换
                            onClick = { onEditRule(it.id) }, // 点击编辑
                            onDelete = null, // 订阅不允许删除
                            showUsage = true, // 展示作者与使用量（来源于 Gist 订阅数）
                            usageHeader = "共 ${subscribed.size} 条 · 使用量（订阅数）${formatCount(subscribed.maxOfOrNull { it.subscribers } ?: 0)}" // 使用量=订阅源的订阅数
                        )
                    }
                    InactiveSubscribedSection( // 未安装应用折叠区
                        inactive = subscribedInactive, // 未安装规则列表
                        expanded = inactiveExpanded, // 展开状态
                        onToggleExpanded = { inactiveExpanded = !inactiveExpanded } // 切换展开
                    )
                }
                2 -> BuiltInContent( // 内置规则列表（按合集分组）
                    groups = builtInGroups, // 内置合集分组
                    disabledIds = disabledIds, // 禁用集合
                    onToggle = { r, on -> vm.setRuleEnabled(r.id, on) }, // 单条开关切换
                    onToggleGroup = { group, on -> // 整个合集一键启用/禁用
                        vm.setRulesEnabled(group.rules.map { it.id }, on) // 批量写入
                    },
                    onPreview = { name -> preview = name to onPreviewBuiltIn(name) } // 触发预览
                )
            }
        }
    }

    // 删除确认对话框：先清空 deleteTarget 再执行删除，避免重组期间状态丢失
    deleteTarget?.let { rule -> // 待删除规则非空时显示对话框
        AlertDialog( // 对话框
            onDismissRequest = { deleteTarget = null }, // 关闭即清空
            title = { Text("删除本地规则？") },
            text = { Text("${rule.name}\n${rule.id}") }, // 内容显示名称与 ID
            confirmButton = { // 确认按钮
                OutlinedButton(onClick = { // 点击删除
                    val target = rule // 暂存目标
                    deleteTarget = null // 先清空状态
                    vm.deleteLocalRule(target.id) // 异步删除（经 ViewModel）
                }) { Text("删除") } // 按钮文案
            },
            dismissButton = { // 取消按钮
                OutlinedButton(onClick = { deleteTarget = null }) { Text("取消") } // 关闭对话框
            }
        )
    }

    // 内置规则文件预览弹窗：展示选中的内置规则文件 JSON 原文
    preview?.let { (name, content) -> // 有预览目标时显示
        AlertDialog( // 对话框
            onDismissRequest = { preview = null }, // 关闭即清空
            title = { Text(name) }, // 标题为文件名
            text = { // 内容区
                Surface(Modifier.height(360.dp)) { // 限定高度
                    Text(content ?: "(读取失败)", fontSize = 11.sp, modifier = Modifier.padding(8.dp)) // 显示内容或失败提示
                }
            },
            confirmButton = { // 关闭按钮
                OutlinedButton(onClick = { preview = null }) { Text("关闭") }
            }
        )
    }

    // 粘贴导入弹窗：直接粘贴 RuleSet JSON 代码导入（与文件导入同一格式）
    if (shareOpen) ShareSettingsDialog(settings) { shareOpen = false } // 分享设置

    if (pasteOpen) { // 展开时显示
        AlertDialog( // 对话框
            onDismissRequest = { pasteOpen = false },
            title = { Text("粘贴 JSON 导入") },
            text = { // 内容区
                Column { // 纵向容器
                    Text( // 说明文案
                        "粘贴导出/分享的 RuleSet JSON 内容，与文件导入格式一致。", // 提示
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField( // 多行文本框
                        value = pasteText, // 绑定粘贴文本
                        onValueChange = { pasteText = it }, // 输入回调
                        placeholder = { Text("{\n  \"name\": ...,\n  \"rules\": [ ... ]\n}", fontSize = 11.sp) }, // 占位示例
                        modifier = Modifier.fillMaxWidth().height(200.dp), // 占满宽度并限定高度
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp) // 小字号便于查看 JSON
                    )
                }
            },
            confirmButton = { // 导入按钮
                OutlinedButton( // 描边按钮
                    onClick = { // 点击导入
                        onImportFromText(pasteText.trim()) // 触发粘贴导入
                        pasteOpen = false // 关闭对话框
                        pasteText = "" // 清空文本
                    },
                    enabled = pasteText.isNotBlank() // 非空才可点
                ) { Text("导入") }
            },
            dismissButton = { // 取消按钮
                OutlinedButton(onClick = { pasteOpen = false }) { Text("取消") } // 关闭对话框
            }
        )
    }

    // 添加订阅源弹窗：粘贴 Gist 链接/ID 或任意 RuleSet JSON 链接
    if (addSourceOpen) { // 展开时显示
        AlertDialog( // 对话框
            onDismissRequest = { addSourceOpen = false },
            title = { Text("添加订阅源") },
            text = { // 内容区
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { // 纵向容器
                    OutlinedTextField( // 名称输入框
                        value = addName, // 绑定名称
                        onValueChange = { addName = it }, // 输入回调
                        label = { Text("名称（可选）") }, // 标签
                        placeholder = { Text("例如：我的规则") }, // 占位
                        modifier = Modifier.fillMaxWidth(), // 占满
                        singleLine = true // 单行
                    )
                    OutlinedTextField( // 链接输入框
                        value = addUrl, // 绑定链接
                        onValueChange = { addUrl = it }, // 输入回调
                        label = { Text("订阅链接") }, // 标签
                        placeholder = { Text("Gist 链接/ID，或任意 RuleSet JSON 链接") }, // 占位
                        modifier = Modifier.fillMaxWidth(), // 占满
                        singleLine = true // 单行
                    )
                }
            },
            confirmButton = { // 添加按钮
                OutlinedButton( // 描边按钮
                    onClick = { // 点击添加并立即同步
                        scope.launch { // 异步执行
                            val src = subscriptions.add(addName.trim(), addUrl.trim()) // 新增源（自动识别类型）
                            addSourceOpen = false // 关闭对话框
                            syncingId = src.id // 标记该源同步中
                            val r = syncer.syncAndPersist(src, subscriptions, repo) // 立即同步一次
                            syncingId = null // 解除
                            val msg = if (r.success) "添加成功，同步 ${r.ruleCount} 条规则" else "添加失败：${r.error}" // 结果文案
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() // 主线程 Toast 提示结果
                        }
                    },
                    enabled = SubscriptionUrls.isValid(addUrl) // 链接合法才可点
                ) { Text("添加并同步") }
            },
            dismissButton = { // 取消按钮
                OutlinedButton(onClick = { addSourceOpen = false }) { Text("取消") } // 关闭对话框
            }
        )
    }
}

/**
 * 规则列表内容：空态提示或卡片列表，供本地/订阅 Tab 共用。
 *
 * @param rules 待展示的规则列表。
 * @param disabledIds 已禁用规则 ID 集合，用于计算卡片开关状态。
 * @param emptyHint 列表为空时居中显示的提示文案。
 * @param onToggle 规则开关切换回调，参数为规则与目标布尔值。
 * @param onClick 点击卡片回调（跳转编辑），参数为规则。
 * @param onDelete 删除按钮回调；为 null 时不显示删除按钮（订阅 Tab）。
 * @param showUsage 是否在卡片上展示作者与使用量等社区数据（订阅 Tab 用）。
 * @param usageHeader 列表顶部的使用量汇总文案；为 null 时不显示汇总头。
 * @param uploadedUsageById 规则 ID → 社区使用量映射；供本地"已分享"规则联动展示（本地 Tab 用）。
 */
@Composable // 标记为 Composable
private fun RuleListContent( // 规则列表内容
    rules: List<Rule>, // 规则列表
    disabledIds: Set<String>, // 禁用集合
    emptyHint: String, // 空态提示
    onToggle: (Rule, Boolean) -> Unit, // 开关切换
    onClick: (Rule) -> Unit, // 点击卡片
    onDelete: ((Rule) -> Unit)?, // 删除回调，可为空
    showUsage: Boolean = false, // 是否展示社区使用量数据
    usageHeader: String? = null, // 顶部使用量汇总文案
    uploadedUsageById: Map<String, Int> = emptyMap(), // 已分享本地规则的使用量映射
    overrides: Map<String, RuleSource> = emptyMap() // 被覆盖规则 ID → 覆盖来源
) {
    if (rules.isEmpty()) { // 列表为空
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { // 居中容器
            Text(emptyHint, color = MaterialTheme.colorScheme.outline, fontSize = 13.sp) // 提示文案
        }
        return // 直接返回
    }
    LazyColumn( // 懒加载列表
        Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp) // 项间距
    ) {
        if (usageHeader != null) { // 有汇总头则作为首项渲染
            item(key = "usage_header") { // 汇总头项
                Text( // 汇总文案
                    usageHeader,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold, // 半粗体
                    color = MaterialTheme.colorScheme.primary, // 主色
                    modifier = Modifier.padding(bottom = 2.dp) // 底部间距
                )
            }
        }
        items(rules, key = { it.id }) { rule -> // 按规则 ID 作为 key
            RuleCard( // 单条规则卡片
                rule = rule, // 规则
                active = rule.enabled && rule.id !in disabledIds, // 是否激活
                onToggle = { on -> onToggle(rule, on) }, // 开关切换
                onClick = { onClick(rule) }, // 点击卡片
                onDelete = onDelete?.let { { it(rule) } }, // 删除回调
                showUsage = showUsage, // 是否展示使用量
                // 已分享的本地规则联动社区使用量：仅当 uploaded 为真时取值，否则 null
                uploadedUsage = if (rule.uploaded) uploadedUsageById[rule.id] else null, // 已分享规则的使用量
                overriddenBy = overrides[rule.id] // 被订阅规则覆盖时在卡片上标注
            )
        }
    }
}

/**
 * 内置规则 Tab 内容：按"合集"分组展示，每个合集可整体启用/禁用，也可切换单条规则。
 *
 * @param groups 内置规则合集分组（每个 [RuleGroup] 对应一个 assets/rules 文件）。
 * @param disabledIds 已禁用规则 ID 集合。
 * @param onToggle 单条规则开关切换回调。
 * @param onToggleGroup 整个合集一键启用/禁用回调。
 * @param onPreview 点击合集预览按钮回调，参数为合集来源文件名，触发原文预览弹窗。
 */
@Composable // 标记为 Composable
private fun BuiltInContent( // 内置规则内容（按合集分组）
    groups: List<RuleGroup>, // 合集分组列表
    disabledIds: Set<String>, // 禁用集合
    onToggle: (Rule, Boolean) -> Unit, // 单条开关切换
    onToggleGroup: (RuleGroup, Boolean) -> Unit, // 整组开关切换
    onPreview: (String) -> Unit // 预览回调
) {
    if (groups.isEmpty()) { // 无合集
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { // 居中容器
            Text("暂无内置规则合集", color = MaterialTheme.colorScheme.outline, fontSize = 13.sp) // 提示文案
        }
        return // 直接返回
    }
    LazyColumn( // 懒加载列表
        Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp) // 合集间距
    ) {
        items(groups, key = { it.fileName }) { group -> // 每个合集一项
            val total = group.rules.size // 合集规则总数
            val enabledCount = group.rules.count { it.id !in disabledIds } // 已启用数量
            val allOn = enabledCount == total // 是否全部启用
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { // 合集纵向容器
                Surface( // 合集头部卡片
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant // 头部底色（区别于规则卡片）
                ) {
                    Row( // 头部横向布局
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon( // 合集图标
                            Icons.Filled.Folder, contentDescription = null, // 文件夹图标
                            tint = MaterialTheme.colorScheme.primary, // 主色
                            modifier = Modifier.size(20.dp) // 图标尺寸
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) { // 名称与计数列
                            Text( // 合集名
                                group.name, // 名称
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold // 半粗体
                            )
                            Text( // 启用计数
                                "已启用 $enabledCount / $total 条",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton( // 预览原文按钮
                            onClick = { onPreview(group.fileName) }, // 触发预览
                            modifier = Modifier.size(32.dp) // 按钮尺寸
                        ) {
                            Icon( // 文档图标
                                Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = "预览原文", // 无障碍描述
                                tint = MaterialTheme.colorScheme.outline, // 灰色
                                modifier = Modifier.size(18.dp) // 图标尺寸
                            )
                        }
                        Switch( // 整组开关
                            checked = allOn, // 全部启用时选中
                            onCheckedChange = { onToggleGroup(group, it) } // 一键启用/禁用整个合集
                        )
                    }
                }
                group.rules.forEach { rule -> // 合集内每条规则
                    RuleCard( // 规则卡片
                        rule = rule, // 规则
                        active = rule.enabled && rule.id !in disabledIds, // 是否激活
                        onToggle = { on -> onToggle(rule, on) }, // 单条开关切换
                        onClick = null, // 内置规则不可点击编辑
                        onDelete = null // 内置规则不可删除
                    )
                }
            }
        }
    }
}

/**
 * 未安装应用的订阅规则折叠区。
 *
 * 设计：规则库全量下发，但部分应用用户尚未安装。这些规则的 packageName 不在当前
 * 已安装应用列表中，暂不参与匹配；折叠在此统一展示，等用户安装对应应用后，
 * 下次进入规则页重新 reload 会自动把这些规则移入"已安装"列表并生效。
 *
 * @param inactive 未安装应用的订阅规则列表。
 * @param expanded 折叠区是否展开。
 * @param onToggleExpanded 点击标题行切换展开状态的回调。
 */
@Composable // 标记为 Composable
private fun InactiveSubscribedSection( // 未安装应用折叠区
    inactive: List<Rule>, // 未安装规则列表
    expanded: Boolean, // 展开状态
    onToggleExpanded: () -> Unit // 切换展开回调
) {
    if (inactive.isEmpty()) return // 无未安装规则则不显示
    Surface( // 折叠卡片容器
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), // 外边距
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant // 浅灰底，区分于已安装规则
    ) {
        Column { // 纵向布局
            Row( // 标题行（可点击展开）
                Modifier.fillMaxWidth().clickable(onClick = onToggleExpanded).padding(horizontal = 12.dp, vertical = 10.dp), // 占满、可点击、内边距
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text( // 标题文字
                    "未安装应用（${inactive.size} 条）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium, // 中等粗细
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f) // 占满剩余宽度
                )
                Text( // 展开箭头
                    if (expanded) "▾" else "▸", // 展开/收起箭头字符
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (expanded) { // 展开时显示列表
                inactive.forEach { rule -> // 遍历每条未安装规则
                    Text( // 规则行（只读灰显，不可操作）
                        "${rule.name} · ${rule.packageName}", // 应用名 + 包名
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, // 次要色（灰显）
                        maxLines = 1, // 单行
                        overflow = TextOverflow.Ellipsis, // 超出省略号
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

/**
 * 圆角方形 FAB：使用 primaryContainer 浅青绿底色 + primary 色加号图标，
 * 替代标准圆形 FAB，更贴合设计稿的柔和风格。
 *
 * @param onClick 点击回调。
 * @param contentDescription 无障碍描述。
 */
@Composable // 标记为 Composable
private fun RoundedSquareFab( // 圆角方形悬浮按钮
    onClick: () -> Unit, // 点击回调
    contentDescription: String // 无障碍描述
) {
    Surface( // Surface 容器提供阴影
        onClick = onClick, // 点击回调
        shape = RoundedCornerShape(20.dp), // 大圆角方形（类胶囊）
        color = MaterialTheme.colorScheme.primaryContainer, // 浅青绿底色
        shadowElevation = 6.dp, // 阴影高度
        modifier = Modifier.size(56.dp) // 尺寸
    ) {
        Box(contentAlignment = Alignment.Center) { // 居中容器
            Icon( // 加号图标
                Icons.Filled.Add, contentDescription = contentDescription, // 图标与描述
                tint = MaterialTheme.colorScheme.primary, // 主色图标
                modifier = Modifier.size(28.dp) // 图标尺寸
            )
        }
    }
}
