package com.ltt.gkd.notification.ui // 声明包名，通知管理 UI 所在的包

import androidx.compose.foundation.clickable // 导入点击修饰符
import androidx.compose.foundation.horizontalScroll // 导入横向滚动（模式选择条，§10.5）
import androidx.compose.foundation.layout.Arrangement // 导入排列方向
import androidx.compose.foundation.layout.Column // 导入纵向容器
import androidx.compose.foundation.layout.Row // 导入横向容器
import androidx.compose.foundation.layout.Spacer // 导入占位
import androidx.compose.foundation.layout.fillMaxSize // 导入填满尺寸
import androidx.compose.foundation.layout.fillMaxWidth // 导入填满宽度
import androidx.compose.foundation.layout.height // 导入高度
import androidx.compose.foundation.layout.padding // 导入内边距
import androidx.compose.foundation.layout.size // 导入尺寸
import androidx.compose.foundation.layout.width // 导入宽度
import androidx.compose.foundation.rememberScrollState // 导入滚动状态
import androidx.compose.foundation.shape.RoundedCornerShape // 导入圆角 Shape
import androidx.compose.foundation.verticalScroll // 导入纵向滚动修饰符
import androidx.compose.material.icons.Icons // 导入图标集合
import androidx.compose.material.icons.automirrored.filled.ArrowBack // 导入返回箭头
import androidx.compose.material.icons.filled.Add // 导入加号图标（添加规则）
import androidx.compose.material3.AlertDialog // 导入对话框
import androidx.compose.material3.ExperimentalMaterial3Api // 导入实验性 API
import androidx.compose.material3.FilledTonalButton // 导入色调按钮（添加规则）
import androidx.compose.material3.Icon // 导入图标组件
import androidx.compose.material3.IconButton // 导入图标按钮
import androidx.compose.material3.MaterialTheme // 导入主题
import androidx.compose.material3.OutlinedButton // 导入描边按钮（动作选择）
import androidx.compose.material3.OutlinedTextField // 导入描边文本框
import androidx.compose.material3.Scaffold // 导入骨架
import androidx.compose.material3.Surface // 导入 Surface 容器
import androidx.compose.material3.Switch // 导入开关
import androidx.compose.material3.Text // 导入文本
import androidx.compose.material3.TextButton // 导入文本按钮
import androidx.compose.material3.TopAppBar // 导入顶部栏
import androidx.compose.runtime.Composable // 标记为 Composable
import androidx.compose.runtime.collectAsState // 导入 collectAsState
import androidx.compose.runtime.getValue // 导入 getValue
import androidx.compose.runtime.mutableStateOf // 导入可变状态
import androidx.compose.runtime.remember // 导入 remember
import androidx.compose.runtime.rememberCoroutineScope // 导入协程作用域
import androidx.compose.runtime.setValue // 导入 setValue
import androidx.compose.ui.Alignment // 导入对齐
import androidx.compose.ui.Modifier // 导入修饰符
import androidx.compose.ui.text.font.FontWeight // 导入字体粗细
import androidx.compose.ui.unit.dp // 导入 dp
import androidx.compose.ui.unit.sp // 导入 sp
import com.ltt.gkd.App // 导入 App 单例（模式/设置默认参数）
import com.ltt.gkd.notification.data.NotificationActionType // 导入动作枚举
import com.ltt.gkd.notification.data.NotificationModeLibrary // 导入模式库（默认模式常量）
import com.ltt.gkd.notification.data.NotificationModeStore // 导入模式存储
import com.ltt.gkd.notification.data.NotificationRule // 导入通知规则
import com.ltt.gkd.notification.data.NotificationRuleStore // 导入规则存储
import kotlinx.coroutines.launch // 导入协程启动

/**
 * 过滤详情页（§5.46 由"通知过滤与历史"改名，聚焦拦截规则配置）。
 *
 * 布局（单页滚动）：
 * 0. 拦截模式选择条（§5.46：三模式 chips 居中，严格模式切换需确认）
 * 1. 过滤规则区：当前模式预置规则折叠明细（词库透明）+ 自定义规则卡片列表（叠加说明）
 *
 * 累计拦截统计/7 天趋势图/拦截历史已移至独立页 [NotificationRecordScreen]（首页"累计拦截"入口进入）。
 *
 * @param ruleStore 通知规则存储（App 单例）
 * @param onBack 点击返回回调
 * @param settings 设置存储（读写当前拦截模式，§10.5）
 * @param modeStore 拦截模式存储（App 单例，预置词库数据源）
 */
@OptIn(ExperimentalMaterial3Api::class) // 启用实验性 API
@Composable // 标记为 Composable
fun NotificationScreen( // 过滤详情主组件
    ruleStore: NotificationRuleStore, // 规则存储
    onBack: () -> Unit, // 返回回调
    settings: com.ltt.gkd.data.prefs.SettingsStore = App.get().settings, // 设置存储（模式读写，默认 App 单例）
    modeStore: NotificationModeStore = App.get().notificationModes // 模式存储（默认 App 单例）
) {
    val scope = rememberCoroutineScope() // 协程作用域（规则增删改的异步写入）
    val rules by ruleStore.rules.collectAsState(initial = emptyList()) // 自定义规则列表状态
    val currentModeId by settings.notificationMode.collectAsState(initial = NotificationModeLibrary.DEFAULT_MODE_ID) // 当前模式（§10.5）
    val allModes = modeStore.modes // 全部预置模式（内存缓存，不重组）
    val currentMode = allModes.firstOrNull { it.id == currentModeId } // 当前模式对象

    // ---- 编辑对话框状态：null = 关闭；非 null = 正在新建/编辑的规则草稿 ----
    var editing by remember { mutableStateOf<NotificationRule?>(null) } // 编辑中的规则草稿
    // ---- 严格模式切换确认（§10.5：唯一需要确认的模式切换，警示误杀风险） ----
    var strictConfirmTarget by remember { mutableStateOf<String?>(null) } // 待确认切换的模式 ID（null = 无确认待处理）

    if (strictConfirmTarget != null) { // 严格模式确认对话框
        AlertDialog( // 对话框
            onDismissRequest = { strictConfirmTarget = null }, // 点外部关闭
            title = { Text("切换到严格模式") }, // 标题
            text = { Text(allModes.firstOrNull { it.id == strictConfirmTarget }?.warnings ?: "严格模式拦截范围较大，确定开启吗？") }, // 目标模式的警示文案（词库携带）
            confirmButton = { // 确认按钮
                TextButton(onClick = { // 确认切换
                    val target = strictConfirmTarget ?: return@TextButton // 先取非空快照（§5.47：防协程异步执行时变量已置空）
                    scope.launch { settings.setNotificationMode(target) } // 写入模式（用局部非空值，不受外部状态置空影响）
                    strictConfirmTarget = null // 关闭对话框
                }) { Text("开启") } // 文案
            },
            dismissButton = { // 取消按钮
                TextButton(onClick = { strictConfirmTarget = null }) { Text("取消") } // 关闭
            }
        )
    }

    Scaffold( // 骨架
        topBar = { // 顶部栏
            TopAppBar( // 顶部应用栏
                title = { Text("过滤详情") }, // 标题（§5.46 改名）
                navigationIcon = { // 返回按钮
                    IconButton(onClick = onBack) { // 点击触发返回
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") // 返回箭头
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
            // ---- ⓪ 拦截模式选择条（§5.46：三模式 chips 居中，一键切换，即时生效） ----
            Text( // 区标题
                "拦截模式", // 文案
                fontSize = 11.sp, // 字号
                fontWeight = FontWeight.SemiBold, // 半粗体
                color = MaterialTheme.colorScheme.onSurfaceVariant, // 次要色
                modifier = Modifier.padding(start = 16.dp, top = 8.dp) // 内边距
            )
            Row( // 模式 chips 横向行（居中）
                Modifier // 修饰符链
                    .fillMaxWidth() // 占满
                    .horizontalScroll(rememberScrollState()), // 横向滚动（小屏容纳 3 chips）
                horizontalArrangement = Arrangement.Center // 居中（§5.46 用户反馈：原靠左不美观）
            ) {
                allModes.forEach { mode -> // 遍历预置模式
                    val selected = mode.id == currentModeId // 是否当前模式
                    Surface( // 单个模式 chip
                        shape = RoundedCornerShape(16.dp), // 胶囊圆角
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer // 选中：主容器色
                        else MaterialTheme.colorScheme.surface, // 未选中：表面色
                        tonalElevation = if (selected) 0.dp else 1.dp, // 未选中轻 tonal 区分
                        border = if (selected) null // 选中无描边
                        else androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), // 未选中描边
                        modifier = Modifier // 修饰符链
                            .padding(horizontal = 4.dp) // chip 左右留白
                            .clickable { // 点击切换模式
                                if (mode.id == currentModeId) return@clickable // 已是当前模式，无操作
                                if (mode.warnings != null) { // 严格模式：需确认（唯一带警示的模式）
                                    strictConfirmTarget = mode.id // 弹确认对话框
                                } else { // 其它模式：立即应用
                                    scope.launch { settings.setNotificationMode(mode.id) } // 写入（组装流即时生效）
                                }
                            }
                    ) {
                        Column( // chip 内容
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp), // 内边距
                            horizontalAlignment = Alignment.CenterHorizontally // 居中
                        ) {
                            Text( // 模式名
                                mode.name, // 文案
                                fontSize = 13.sp, // 字号
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, // 选中加粗
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer // 选中前景
                                else MaterialTheme.colorScheme.onSurface // 未选中常规色
                            )
                            Text( // 规则数小字（词库透明）
                                "${mode.rules.size} 条规则", // 数量
                                fontSize = 9.sp, // 极小字
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f) // 选中半透明
                                else MaterialTheme.colorScheme.onSurfaceVariant // 未选中次要色
                            )
                        }
                    }
                }
            }
            Text( // 当前模式说明（一行，模式定位透明）
                currentMode?.description ?: "", // 说明文案（模式库携带）
                fontSize = 11.sp, // 字号
                color = MaterialTheme.colorScheme.onSurfaceVariant, // 次要色
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp) // 内边距
            )

            Spacer(Modifier.height(8.dp)) // 间距

            // ---- ① 过滤规则区（§10.5 改造：预置词库折叠 + 自定义规则叠加） ----
            // 预置词库折叠明细（当前模式词库透明展示，只读不可编辑）
            var presetExpanded by remember { mutableStateOf(false) } // 预置折叠状态
            Row( // 预置区标题行（点击折叠/展开）
                Modifier.fillMaxWidth().clickable { presetExpanded = !presetExpanded }.padding(horizontal = 16.dp, vertical = 6.dp), // 占满可点击内边距
                horizontalArrangement = Arrangement.SpaceBetween, // 两端对齐
                verticalAlignment = Alignment.CenterVertically // 垂直居中
            ) {
                Text( // 预置区标题
                    "预置规则 · ${currentMode?.name ?: "当前模式"}（${currentMode?.rules?.size ?: 0} 条）", // 文案（模式名+数量）
                    fontSize = 11.sp, // 字号
                    fontWeight = FontWeight.SemiBold, // 半粗体
                    color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                )
                Text( // 折叠指示
                    if (presetExpanded) "收起 ▲" else "词库 ▼", // 方向箭头
                    fontSize = 11.sp, // 字号
                    color = MaterialTheme.colorScheme.outline // 描边色
                )
            }
            if (presetExpanded) { // 展开时显示词库明细
                currentMode?.rules?.forEach { rule -> // 遍历当前模式预置规则
                    Surface( // 预置规则明细行（只读）
                        shape = RoundedCornerShape(12.dp), // 圆角
                        color = MaterialTheme.colorScheme.surface, // 表面色
                        tonalElevation = 1.dp, // 轻 tonal
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp) // 边距
                    ) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) { // 内容列
                            Text( // 规则名
                                "${rule.name}（${actionLabel(rule.action)}）", // 名称+动作
                                fontSize = 12.sp, // 字号
                                fontWeight = FontWeight.SemiBold // 半粗
                            )
                            Text( // 关键词透明展示
                                rule.keywords.joinToString(" / "), // 全部关键词
                                fontSize = 10.sp, // 字号
                                color = MaterialTheme.colorScheme.onSurfaceVariant, // 次要色
                                modifier = Modifier.padding(top = 2.dp) // 顶部间距
                            )
                        }
                    }
                }
            }
            Row( // 自定义规则区标题行 + 添加按钮
                Modifier.fillMaxWidth().padding(horizontal = 16.dp), // 水平内边距
                horizontalArrangement = Arrangement.SpaceBetween, // 两端对齐
                verticalAlignment = Alignment.CenterVertically // 垂直居中
            ) {
                Text( // 自定义区标题
                    "自定义规则（${rules.size}）· 叠加于模式之上", // 文案（含数量+叠加语义）
                    fontSize = 11.sp, // 字号
                    fontWeight = FontWeight.SemiBold, // 半粗体
                    color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                )
                FilledTonalButton( // 添加规则按钮（v5 色调按钮）
                    onClick = { editing = NotificationRule(id = "", name = "") }, // 新建草稿（ID 空=新建时自动生成）
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp) // 紧凑内边距
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(14.dp)) // 加号图标
                    Spacer(Modifier.width(4.dp)) // 间距
                    Text("添加规则", fontSize = 12.sp) // 文案
                }
            }
            Spacer(Modifier.height(6.dp)) // 间距
            if (rules.isEmpty()) { // 无自定义规则空态
                Text( // 空态提示
                    "暂无自定义规则。预置模式词库已生效；\n添加自定义规则可覆盖或补充模式（优先级更高）。", // 说明文案（叠加语义）
                    fontSize = 12.sp, // 字号
                    color = MaterialTheme.colorScheme.outline, // 描边色
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp) // 内边距
                )
            } else { // 自定义规则列表
                rules.forEach { rule -> // 遍历规则
                    RuleCard( // 单条规则卡片
                        rule = rule, // 规则
                        onToggle = { v -> scope.launch { ruleStore.setEnabled(rule.id, v) } }, // 启用开关切换
                        onClick = { editing = rule } // 点击进入编辑
                    )
                }
            }
        }
    }

    // ---- 规则编辑对话框（新建/编辑共用） ----
    editing?.let { draft -> // 存在编辑草稿时显示对话框
        RuleEditDialog( // 编辑对话框
            draft = draft, // 草稿
            isNew = draft.id.isBlank(), // ID 空 = 新建
            onSave = { updated -> // 保存回调
                scope.launch { // 异步写入
                    ruleStore.add(updated) // 添加（ID 空自动生成，同 ID 原位更新）
                    editing = null // 关闭对话框
                }
            },
            onDelete = { id -> // 删除回调（仅编辑已有规则时可见）
                scope.launch { // 异步删除
                    ruleStore.delete(id) // 删除
                    editing = null // 关闭对话框
                }
            },
            onDismiss = { editing = null } // 关闭回调
        )
    }
}

/**
 * 单条过滤规则卡片（v5 圆角卡片）：名称 + 包名/关键词摘要 + 动作徽章 + 启用开关。
 */
@Composable // 标记为 Composable
private fun RuleCard(rule: NotificationRule, onToggle: (Boolean) -> Unit, onClick: () -> Unit) { // 规则卡片
    Surface( // 卡片容器
        shape = RoundedCornerShape(12.dp), // 圆角
        color = MaterialTheme.colorScheme.surface, // 表面色
        tonalElevation = 1.dp, // 轻微 tonal
        modifier = Modifier // 修饰符链
            .fillMaxWidth() // 占满
            .padding(horizontal = 14.dp, vertical = 4.dp) // 卡片间留白
            .clickable(onClick = onClick) // 点击进入编辑
    ) {
        Row( // 横向布局
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp), // 内边距
            verticalAlignment = Alignment.CenterVertically // 垂直居中
        ) {
            Column(Modifier.weight(1f)) { // 文本列占满剩余
                Text( // 规则名
                    rule.name.ifBlank { "未命名规则" }, // 空名兜底
                    fontSize = 14.sp, // 字号
                    fontWeight = FontWeight.SemiBold // 半粗体
                )
                Text( // 摘要行：包名（空=任意） + 关键词（空=全部）
                    buildString { // 构造摘要
                        append(if (rule.packageName.isBlank()) "任意应用" else rule.packageName) // 包名段
                        append(" · ") // 分隔
                        append(if (rule.keywords.isEmpty()) "全部通知" else rule.keywords.joinToString("/")) // 关键词段
                        append(" · ") // 分隔
                        append(actionLabel(rule.action)) // 动作文案
                    },
                    fontSize = 11.sp, // 字号
                    color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                )
            }
            Switch( // 启用开关
                checked = rule.enabled, // 状态
                onCheckedChange = onToggle // 切换回调
            )
        }
    }
}

/**
 * 规则编辑对话框（MVP 表单）：名称/包名/关键词（逗号分隔）/动作四选一 + 删除按钮。
 */
@Composable // 标记为 Composable
private fun RuleEditDialog( // 编辑对话框
    draft: NotificationRule, // 编辑草稿
    isNew: Boolean, // 是否新建
    onSave: (NotificationRule) -> Unit, // 保存回调
    onDelete: (String) -> Unit, // 删除回调
    onDismiss: () -> Unit // 关闭回调
) {
    var name by remember(draft) { mutableStateOf(draft.name) } // 名称本地状态
    var pkg by remember(draft) { mutableStateOf(draft.packageName) } // 包名本地状态
    var keywords by remember(draft) { mutableStateOf(draft.keywords.joinToString("，")) } // 关键词本地状态（中文逗号分隔展示）
    var action by remember(draft) { mutableStateOf(draft.action) } // 动作选择状态

    AlertDialog( // 对话框
        onDismissRequest = onDismiss, // 点外部关闭
        title = { Text(if (isNew) "新建过滤规则" else "编辑过滤规则") }, // 标题按新建/编辑区分
        text = { // 表单区
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { // 表单列
                OutlinedTextField( // 名称输入
                    value = name, // 值
                    onValueChange = { name = it }, // 变更
                    label = { Text("规则名称") }, // 标签
                    singleLine = true, // 单行
                    modifier = Modifier.fillMaxWidth() // 占满
                )
                OutlinedTextField( // 包名输入
                    value = pkg, // 值
                    onValueChange = { pkg = it }, // 变更
                    label = { Text("应用包名（留空 = 任意应用）") }, // 标签注明语义
                    singleLine = true, // 单行
                    modifier = Modifier.fillMaxWidth() // 占满
                )
                OutlinedTextField( // 关键词输入
                    value = keywords, // 值
                    onValueChange = { keywords = it }, // 变更
                    label = { Text("关键词，逗号分隔（留空 = 该应用全部通知）") }, // 标签注明语义
                    modifier = Modifier.fillMaxWidth() // 占满（可多行）
                )
                Text( // 动作选择标题
                    "命中后动作", // 文案
                    fontSize = 12.sp, // 字号
                    color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { // 动作按钮行
                    NotificationActionType.entries.take(2).forEach { type -> // 前两个动作（SILENCE/DISMISS）
                        ActionChip( // 动作选择按钮
                            label = actionLabel(type), // 文案
                            selected = action == type, // 是否选中
                            onClick = { action = type } // 选中
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { // 第二行动作
                    NotificationActionType.entries.drop(2).forEach { type -> // 后两个动作（LOG_ONLY/CHANNEL_ADVICE）
                        ActionChip( // 动作选择按钮
                            label = actionLabel(type), // 文案
                            selected = action == type, // 是否选中
                            onClick = { action = type } // 选中
                        )
                    }
                }
            }
        },
        confirmButton = { // 保存按钮
            TextButton( // 文本按钮
                onClick = { // 点击保存
                    onSave( // 构造更新后的规则
                        draft.copy( // 基于草稿修改
                            name = name.trim().ifBlank { "未命名规则" }, // 名称去空白兜底
                            packageName = pkg.trim(), // 包名去空白
                            keywords = keywords.split("，", ",", "、") // 支持中英文/顿号分隔
                                .map { it.trim() } // 每段去空白
                                .filter { it.isNotEmpty() }, // 过滤空段
                            action = action // 动作
                        )
                    )
                }
            ) { Text("保存") } // 文案
        },
        dismissButton = { // 取消 + 删除
            Row { // 按钮行
                if (!isNew) { // 编辑已有规则时提供删除
                    TextButton(onClick = { onDelete(draft.id) }) { // 删除
                        Text("删除", color = MaterialTheme.colorScheme.error) // 红色警示
                    }
                }
                TextButton(onClick = onDismiss) { Text("取消") } // 取消
            }
        }
    )
}

/**
 * 动作选择小按钮（选中描边主色，未选中描边淡色）。
 */
@Composable // 标记为 Composable
private fun ActionChip(label: String, selected: Boolean, onClick: () -> Unit) { // 动作选择按钮
    OutlinedButton( // 描边按钮
        onClick = onClick, // 点击选中
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp) // 紧凑内边距
    ) {
        Text( // 文案
            label, // 文本
            fontSize = 11.sp, // 字号
            color = if (selected) MaterialTheme.colorScheme.primary // 选中主色
            else MaterialTheme.colorScheme.onSurfaceVariant, // 未选中次要色
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal // 选中加粗
        )
    }
}

/**
 * 动作枚举转界面文案。
 */
private fun actionLabel(type: NotificationActionType): String = when (type) { // 动作文案
    NotificationActionType.SILENCE -> "静默" // 静默
    NotificationActionType.DISMISS -> "清除" // 清除
    NotificationActionType.LOG_ONLY -> "仅记录" // 记录
    NotificationActionType.CHANNEL_ADVICE -> "渠道建议" // 建议
}
