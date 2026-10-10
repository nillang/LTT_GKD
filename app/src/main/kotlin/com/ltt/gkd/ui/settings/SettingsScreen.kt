package com.ltt.gkd.ui.settings // 声明包名

import androidx.compose.foundation.background // 导入背景修饰符
import androidx.compose.foundation.clickable // 导入点击修饰符
import androidx.compose.foundation.layout.Arrangement // 导入排列方向
import androidx.compose.foundation.layout.Box // 导入 Box
import androidx.compose.foundation.layout.Column // 导入纵向容器
import androidx.compose.foundation.layout.Row // 导入横向容器
import androidx.compose.foundation.layout.Spacer // 导入占位
import androidx.compose.foundation.layout.fillMaxSize // 导入填满尺寸
import androidx.compose.foundation.layout.fillMaxWidth // 导入填满宽度
import androidx.compose.foundation.layout.height // 导入高度
import androidx.compose.foundation.layout.padding // 导入内边距
import androidx.compose.foundation.layout.size // 导入尺寸
import androidx.compose.foundation.rememberScrollState // 导入滚动状态
import androidx.compose.foundation.shape.CircleShape // 导入圆形 Shape（保活提示序号徽章）
import androidx.compose.foundation.shape.RoundedCornerShape // 导入圆角 Shape
import androidx.compose.foundation.verticalScroll // 导入纵向滚动修饰符
import androidx.compose.material.icons.Icons // 导入图标集合
import androidx.compose.material.icons.automirrored.filled.Article // 导入文章图标
import androidx.compose.material.icons.filled.Checklist // 导入清单图标
import androidx.compose.material.icons.filled.History // 导入历史图标（应用打开记录）
import androidx.compose.material.icons.filled.Info // 导入信息图标
import androidx.compose.material.icons.filled.ExpandLess // 导入收起图标
import androidx.compose.material.icons.filled.ExpandMore // 导入展开图标
import androidx.compose.material.icons.filled.Notifications // 导入通知图标
import androidx.compose.material.icons.filled.PowerSettingsNew // 导入电源图标
import androidx.compose.material.icons.filled.QrCodeScanner // 导入扫码图标
import androidx.compose.material.icons.filled.Shield // 导入盾牌图标
import androidx.compose.material.icons.filled.Sync // 导入同步图标
import androidx.compose.material3.Icon // 导入图标组件
import androidx.compose.material3.MaterialTheme // 导入主题
import androidx.compose.material3.OutlinedTextField // 导入描边文本框
import androidx.compose.material3.Surface // 导入 Surface
import androidx.compose.material3.Switch // 导入开关
import androidx.compose.material3.Text // 导入文本
import androidx.compose.runtime.Composable // 导入 Composable 注解
import androidx.compose.runtime.LaunchedEffect // 导入 LaunchedEffect
import androidx.compose.runtime.collectAsState // 导入 collectAsState
import androidx.compose.runtime.getValue // 导入 getValue
import androidx.compose.runtime.mutableStateOf // 导入可变状态
import androidx.compose.runtime.remember // 导入 remember
import androidx.compose.runtime.rememberCoroutineScope // 导入协程作用域
import androidx.compose.runtime.setValue // 导入 setValue
import androidx.compose.ui.Alignment // 导入对齐
import androidx.compose.ui.Modifier // 导入修饰符
import androidx.compose.ui.graphics.Color // 导入 Color 类
import androidx.compose.ui.graphics.vector.ImageVector // 导入图标矢量
import androidx.compose.ui.text.font.FontWeight // 导入字体粗细
import androidx.compose.ui.text.input.PasswordVisualTransformation // 导入密码掩码
import androidx.compose.ui.unit.dp // 导入 dp
import androidx.compose.ui.unit.sp // 导入 sp
import androidx.compose.runtime.DisposableEffect // 导入 DisposableEffect（电池豁免状态监听 §5.43）
import androidx.compose.ui.platform.LocalContext // 导入 LocalContext（电池豁免查询/意图 §5.43）
import androidx.lifecycle.Lifecycle // 导入 Lifecycle（ON_RESUME 刷新豁免状态 §5.43）
import androidx.lifecycle.LifecycleEventObserver // 导入 LifecycleEventObserver（生命周期观察 §5.43）
import androidx.compose.ui.platform.LocalLifecycleOwner // 导入 LocalLifecycleOwner（生命周期属主 §5.43）
import android.content.Context // 导入 Context（取 PowerManager §5.43）
import android.content.Intent // 导入 Intent（电池豁免意图 §5.43）
import android.net.Uri // 导入 Uri（豁免意图数据 §5.43）
import android.os.PowerManager // 导入 PowerManager（电池豁免查询 §5.43）
import com.ltt.gkd.data.prefs.SettingsStore // 导入设置存储
import com.ltt.gkd.ui.theme.AccentBlue // 导入强调蓝色（亮色）
import com.ltt.gkd.ui.theme.AccentOrange // 导入强调橙色（亮色）
import com.ltt.gkd.ui.theme.WarningContainer // 导入警告容器色（粉桃色）
import com.ltt.gkd.ui.theme.OnWarningContainer // 导入警告容器前景色（深红褐色）
import com.ltt.gkd.ui.theme.BlueBadgeBg // 导入蓝色徽章背景（亮色）
import com.ltt.gkd.ui.theme.OrangeBadgeBg // 导入橙色徽章背景（亮色）
import com.ltt.gkd.ui.theme.DarkBlueBadgeBg // 导入深色蓝色徽章背景
import com.ltt.gkd.ui.theme.DarkOrangeBadgeBg // 导入深色橙色徽章背景
import com.ltt.gkd.ui.theme.DarkAccentBlue // 导入深色模式蓝色前景
import com.ltt.gkd.ui.theme.DarkAccentOrange // 导入深色模式橙色前景
import androidx.compose.foundation.isSystemInDarkTheme // 导入深色主题判断函数
import com.ltt.gkd.util.Logger // 导入日志工具
import kotlinx.coroutines.launch // 导入协程启动

/**
 * 设置（UI v5 ⑥）：基础设置卡片 + 通知管理分区（§10.3）+ 订阅折叠卡片 + 贡献者 + 关于。
 *
 * @param settings 设置存储，提供各项开关与订阅配置的读写。
 * @param serviceOn 无障碍服务是否运行中，控制"无障碍服务"开关状态。
 * @param onOpenAccessibility 点击"无障碍服务"行回调，跳转系统无障碍设置。
 * @param onOpenLogs 点击"日志"行回调，打开日志查看页。
 * @param onOpenWhitelist 点击"应用白名单"行回调，打开应用列表页。
 * @param notifGranted 通知访问权限是否已授权（ON_RESUME 由 Activity 刷新，从系统授权页返回即更新）。
 * @param onOpenNotifPermission 点击通知访问引导回调，跳转系统"通知使用权限"设置页。
 * @param onOpenNotifications 点击"通知管理"入口回调，打开通知管理页（规则/历史/统计）。
 */
@Composable // 标记为 Composable
fun SettingsScreen( // 设置主组件
    settings: SettingsStore, // 设置存储
    serviceOn: Boolean, // 服务状态
    onOpenAccessibility: () -> Unit, // 跳无障碍设置
    onOpenLogs: () -> Unit, // 打开日志
    onOpenWhitelist: () -> Unit, // 打开白名单
    onOpenLaunchHistory: () -> Unit, // 打开应用打开记录
    notifGranted: Boolean = false, // 通知访问权限状态（§10.3）
    onOpenNotifPermission: () -> Unit = {}, // 跳通知使用权限设置（§10.3）
    onOpenNotifications: () -> Unit = {} // 打开通知管理页（§10.3）
) {
    val scope = rememberCoroutineScope() // 协程作用域
    val ocr by settings.ocrEnabled.collectAsState(initial = true) // OCR 兜底
    val sub by settings.subscriptionEnabled.collectAsState(initial = false) // 订阅开关
    val skipNoti by settings.skipNotificationEnabled.collectAsState(initial = false) // 跳过通知
    val notiMgr by settings.notificationEnabled.collectAsState(initial = false) // 通知管理总开关（§10.3）
    val deviceId by settings.deviceId.collectAsState(initial = "") // 设备 ID

    // ---- 文本输入框：用本地状态保证输入流畅，避免 Flow 异步回写导致光标跳开头 ----
    var localSubInterval by remember { mutableStateOf("24") } // 更新间隔本地状态
    var localGhToken by remember { mutableStateOf("") } // Token 本地状态
    var localGistId by remember { mutableStateOf("") } // Gist ID 本地状态
    // 首次加载从 Flow 同步初始值到本地状态
    LaunchedEffect(Unit) { // 组件首次挂载时执行
        settings.subscriptionIntervalHours.collect { localSubInterval = it.toString() } // 同步间隔
        settings.githubToken.collect { localGhToken = it } // 同步 Token
        settings.gistId.collect { localGistId = it } // 同步 Gist ID
    }

    // 订阅卡片展开状态
    var subExpanded by remember { mutableStateOf(false) } // 订阅卡片展开
    // 贡献者卡片展开状态
    var contribExpanded by remember { mutableStateOf(false) } // 贡献者卡片展开

    Column( // 滚动纵向容器
        Modifier
            .fillMaxSize() // 填满
            .background(MaterialTheme.colorScheme.background) // 背景色
            .verticalScroll(rememberScrollState()) // 滚动
            .padding(horizontal = 14.dp) // 水平内边距
            .padding(bottom = 20.dp), // 底部内边距
        verticalArrangement = Arrangement.spacedBy(14.dp) // 项间距
    ) {
        Spacer(Modifier.height(4.dp)) // 顶部留白
        Text( // 标题
            "设置", // 文案
            fontSize = 22.sp, // 字号
            fontWeight = FontWeight.Bold, // 加粗
            modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 2.dp) // 内边距
        )

        if (!serviceOn) { // 服务未运行时显示醒目的保活引导横幅
            KeepAliveBanner(onClick = onOpenAccessibility) // 点击跳无障碍设置
        }

        // ---------- 基础设置 ----------
        SectionTitle("基础设置") // 分区标题
        SettingsCard { // 卡片容器
            val dark = isSystemInDarkTheme() // 判断当前是否深色模式
            ToggleItem( // 无障碍服务
                icon = Icons.Filled.PowerSettingsNew, // 电源图标
                iconBg = MaterialTheme.colorScheme.primaryContainer, // 图标背景
                iconTint = MaterialTheme.colorScheme.primary, // 图标前景
                title = "无障碍服务", // 标题
                subtitle = if (serviceOn) "服务运行中" else "点击开启跳过服务", // 副标题
                checked = serviceOn, // 开关状态
                onCheckedChange = { onOpenAccessibility() } // 点击跳转
            )
            CardDivider() // 分隔线
            ToggleItem( // OCR 兜底
                icon = Icons.Filled.QrCodeScanner, // 扫码图标
                iconBg = if (dark) DarkBlueBadgeBg else BlueBadgeBg, // 蓝色徽章背景（深色适配）
                iconTint = if (dark) DarkAccentBlue else AccentBlue, // 蓝色前景（深色适配）
                title = "OCR 兜底", // 标题
                subtitle = "控件树找不到时截图识别", // 副标题
                checked = ocr, // 开关状态
                onCheckedChange = { v -> scope.launch { settings.setOcr(v) } } // 异步保存
            )
            CardDivider() // 分隔线
            ToggleItem( // 跳过通知
                icon = Icons.Filled.Notifications, // 通知图标
                iconBg = MaterialTheme.colorScheme.primaryContainer, // 主容器色
                iconTint = MaterialTheme.colorScheme.primary, // 主色
                title = "跳过通知", // 标题
                subtitle = "成功跳过时在通知栏提示", // 副标题
                checked = skipNoti, // 开关状态
                onCheckedChange = { v -> scope.launch { settings.setSkipNotification(v) } } // 异步保存
            )
            CardDivider() // 分隔线
            // 日志：纯入口项，点击进入日志查看页（记录始终开启，无需开关）
            ClickItem( // 点击设置项
                icon = Icons.AutoMirrored.Filled.Article, // 文章图标
                iconBg = if (dark) DarkOrangeBadgeBg else OrangeBadgeBg, // 橙色背景（深色适配）
                iconTint = if (dark) DarkAccentOrange else AccentOrange, // 橙色前景（深色适配）
                title = "日志", // 标题
                subtitle = "查看运行日志", // 副标题
                onClick = onOpenLogs // 点击进入日志查看页
            )
            CardDivider() // 分隔线
            ClickItem( // 应用白名单项
                icon = Icons.Filled.Checklist, // 清单图标
                iconBg = MaterialTheme.colorScheme.secondaryContainer, // 次容器色
                iconTint = MaterialTheme.colorScheme.onSecondaryContainer, // 次容器前景
                title = "应用白名单", // 标题
                subtitle = "管理不执行跳过的应用", // 副标题
                onClick = onOpenWhitelist // 点击跳转
            )
            CardDivider() // 分隔线
            ClickItem( // 应用打开记录项
                icon = Icons.Filled.History, // 历史图标
                iconBg = MaterialTheme.colorScheme.tertiaryContainer, // 第三容器色
                iconTint = MaterialTheme.colorScheme.onTertiaryContainer, // 第三容器前景
                title = "应用打开记录", // 标题
                subtitle = "查看各应用打开与跳过结果", // 副标题
                onClick = onOpenLaunchHistory // 点击跳转
            )
        }

        // ---------- 通知管理（§10.3 第二核心功能） ----------
        SectionTitle("通知管理") // 分区标题
        if (notifGranted) { // 已授权：总开关 + 管理页入口
            SettingsCard { // 卡片容器
                val dark = isSystemInDarkTheme() // 判断当前是否深色模式
                ToggleItem( // 通知管理总开关
                    icon = Icons.Filled.Notifications, // 通知图标
                    iconBg = if (dark) DarkBlueBadgeBg else BlueBadgeBg, // 蓝色徽章背景（深色适配）
                    iconTint = if (dark) DarkAccentBlue else AccentBlue, // 蓝色前景（深色适配）
                    title = "通知管理", // 标题
                    subtitle = if (notiMgr) "过滤开启中" else "已授权，过滤未开启", // 副标题（授权与开关状态分开表达）
                    checked = notiMgr, // 开关状态
                    onCheckedChange = { v -> scope.launch { settings.setNotificationEnabled(v) } } // 直接写开关（已授权无需跳转）
                )
                CardDivider() // 分隔线
                ClickItem( // 通知管理页入口
                    icon = Icons.Filled.History, // 历史图标
                    iconBg = MaterialTheme.colorScheme.secondaryContainer, // 次容器色
                    iconTint = MaterialTheme.colorScheme.onSecondaryContainer, // 次容器前景
                    title = "通知过滤与历史", // 标题
                    subtitle = "过滤规则、拦截历史与统计", // 副标题
                    onClick = onOpenNotifications // 打开通知管理页
                )
            }
        } else { // 未授权：醒目引导横幅（复用保活横幅的警告样式，v5 设计语言）
            NotifPermissionBanner(onClick = onOpenNotifPermission) // 点击跳系统"通知使用权限"页
        }

        // ---------- 后台保活引导 ----------
        SectionTitle("后台保活") // 分区标题
        SettingsCard { // 卡片容器
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { // 内容列
                Text( // 说明文字
                    "为避免服务被系统回收导致偶发漏跳，建议优先完成第 1 步；仅当仍偶发被杀时，再按需补充第 2、3 步。", // 文案
                    fontSize = 11.sp, // 字号
                    color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                )
                KeepAliveTip("1", "最近任务界面给小狐加锁（下拉锁定，防一键清理）") // 保活提示 1（首推，成本最低）
                BatteryOptimizeTip() // 保活提示 2：电池优化豁免（§5.43 一键设置，带状态回显）
                KeepAliveTip("3", "允许小狐自启动（ColorOS：设置 → 应用管理 → 小狐 → 自动启动）") // 保活提示 3（可选补充）
            }
        }

        // ---------- 规则订阅（折叠卡片） ----------
        SectionTitle("规则订阅") // 分区标题
        SettingsCard { // 卡片容器
            Row( // 标题行（可点击展开）
                Modifier.fillMaxWidth().clickable { subExpanded = !subExpanded }.padding(14.dp), // 占满、点击切换、内边距
                verticalAlignment = Alignment.CenterVertically // 垂直居中
            ) {
                Icon( // 同步图标
                    Icons.Filled.Sync, contentDescription = null, // 无障碍描述留空
                    tint = MaterialTheme.colorScheme.primary // 主色
                )
                Spacer(Modifier.size(12.dp)) // 间距
                Column(Modifier.weight(1f)) { // 文本列
                    Text("自动更新", fontSize = 14.sp, fontWeight = FontWeight.Bold) // 标题
                    Text( // 副标题
                        if (sub) "自动更新：每${localSubInterval}小时" else "已关闭", // 状态文案
                        fontSize = 11.sp, // 字号
                        color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                    )
                }
                Icon( // 展开/收起图标
                    if (subExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, // 切换图标
                    contentDescription = if (subExpanded) "收起" else "展开", // 无障碍描述
                    tint = MaterialTheme.colorScheme.outline // 描边色
                )
            }
            if (subExpanded) { // 展开时显示
                CardDivider() // 分隔线
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { // 内容列
                    // 提示：订阅源改到「规则 → 订阅」页统一管理
                    Surface( // 提示横幅
                        color = MaterialTheme.colorScheme.primaryContainer, // 主容器色
                        shape = RoundedCornerShape(10.dp), // 圆角
                        modifier = Modifier.fillMaxWidth() // 占满
                    ) {
                        Row( // 横向布局
                            Modifier.padding(10.dp), // 内边距
                            verticalAlignment = Alignment.CenterVertically, // 垂直居中
                            horizontalArrangement = Arrangement.spacedBy(8.dp) // 间距
                        ) {
                            Icon( // 信息图标
                                Icons.Filled.Info, contentDescription = null, // 无障碍描述留空
                                tint = MaterialTheme.colorScheme.primary, // 主色
                                modifier = Modifier.size(18.dp) // 尺寸
                            )
                            Text( // 引导文案
                                "订阅源请在「规则 → 订阅」页添加与管理；此处仅设置自动更新策略", // 文案
                                fontSize = 11.sp, // 字号
                                color = MaterialTheme.colorScheme.onPrimaryContainer // 主容器前景色
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) { // 自动更新开关行
                        Column(Modifier.weight(1f)) { // 文本列
                            Text("自动更新", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) // 标题
                            Text("按间隔后台同步所有启用的订阅源", fontSize = 11.sp, // 副标题
                                color = MaterialTheme.colorScheme.onSurfaceVariant) // 次要色
                        }
                        Switch(checked = sub, onCheckedChange = { // 自动更新开关
                            scope.launch { settings.setSubscription(it) } // 异步保存
                        })
                    }
                    OutlinedTextField( // 更新间隔输入框
                        value = localSubInterval, // 本地状态值
                        onValueChange = { v -> // 输入回调
                            localSubInterval = v // 立即更新本地状态
                            v.toIntOrNull()?.takeIf { it > 0 }?.let { n -> // 仅正整数
                                scope.launch { settings.setSubscriptionInterval(n) } // 异步保存
                            }
                        },
                        label = { Text("更新间隔（小时）") }, // 标签
                        modifier = Modifier.fillMaxWidth(), // 占满
                        singleLine = true // 单行
                    )
                }
            }
        }

        // ---------- 贡献者 ----------
        SectionTitle("贡献者") // 分区标题
        SettingsCard { // 卡片容器
            Row( // 标题行（可点击展开，与"规则订阅"一致的下拉展示）
                Modifier.fillMaxWidth().clickable { contribExpanded = !contribExpanded }.padding(14.dp), // 占满、点击切换、内边距
                verticalAlignment = Alignment.CenterVertically // 垂直居中
            ) {
                Icon(Icons.Filled.Shield, contentDescription = null, // 盾牌图标
                    tint = MaterialTheme.colorScheme.primary) // 主色
                Spacer(Modifier.size(12.dp)) // 间距
                Column(Modifier.weight(1f)) { // 文本列
                    Text("设备 ID", fontSize = 13.sp, fontWeight = FontWeight.Medium) // 标题
                    Text( // 副标题
                        "上传规则标识与 GitHub 配置", // 文案
                        fontSize = 11.sp, // 字号
                        color = MaterialTheme.colorScheme.onSurfaceVariant // 次要色
                    )
                }
                Icon( // 展开/收起图标
                    if (contribExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, // 切换图标
                    contentDescription = if (contribExpanded) "收起" else "展开", // 无障碍描述
                    tint = MaterialTheme.colorScheme.outline // 描边色
                )
            }
            if (contribExpanded) { // 展开时显示详情
                CardDivider() // 分隔线
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { // 详情列
                    Row(verticalAlignment = Alignment.CenterVertically) { // 设备 ID 值行
                        Column(Modifier.weight(1f)) { // 文本列
                            Text("设备 ID", fontSize = 11.sp, // 标签
                                color = MaterialTheme.colorScheme.onSurfaceVariant) // 次要色
                            Text( // 设备 ID 值
                                deviceId.ifEmpty { "（上传规则时自动生成）" }, // 空时提示
                                fontSize = 13.sp, // 字号
                                fontWeight = FontWeight.Medium // 中粗体
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { // Token 列
                        Text("GitHub Token", fontSize = 11.sp, // 标签
                            color = MaterialTheme.colorScheme.onSurfaceVariant) // 次要色
                        OutlinedTextField( // Token 输入框
                            value = localGhToken, // 本地状态值
                            onValueChange = { v -> // 输入回调
                                localGhToken = v // 立即更新本地状态
                                scope.launch { settings.setGithubToken(v) } // 异步保存
                            },
                            placeholder = { Text("ghp_xxxxxxxx") }, // 占位
                            modifier = Modifier.fillMaxWidth(), // 占满
                            singleLine = true, // 单行
                            visualTransformation = PasswordVisualTransformation() // 密码掩码
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { // Gist ID 列
                        Text("Gist ID（上传后自动生成）", fontSize = 11.sp, // 标签
                            color = MaterialTheme.colorScheme.onSurfaceVariant) // 次要色
                        OutlinedTextField( // Gist ID 输入框
                            value = localGistId, // 本地状态值
                            onValueChange = { v -> // 输入回调
                                localGistId = v // 立即更新本地状态
                                scope.launch { settings.setGistId(v) } // 异步保存
                            },
                            placeholder = { Text("自动生成") }, // 占位
                            modifier = Modifier.fillMaxWidth(), // 占满
                            singleLine = true // 单行
                        )
                    }
                    Surface( // 安全提示卡片
                        color = MaterialTheme.colorScheme.secondaryContainer, // 次容器色
                        modifier = Modifier.fillMaxWidth() // 占满
                    ) {
                        Text( // 安全说明
                            "Token 使用 Android Keystore + AES-GCM 加密，Gist 设为私有，仅本地存储", // 文案
                            fontSize = 10.sp, // 小字号
                            color = MaterialTheme.colorScheme.onSecondaryContainer, // 次容器前景
                            modifier = Modifier.padding(10.dp) // 内边距
                        )
                    }
                }
            }
        }

        // ---------- 关于 ----------
        SectionTitle("关于") // 分区标题
        Text( // 版本号
            "小狐 v1.0.0", // 文案
            fontSize = 13.sp, // 字号
            color = MaterialTheme.colorScheme.onSurfaceVariant, // 次要色
            modifier = Modifier.padding(start = 4.dp, bottom = 12.dp) // 内边距
        )
    }
}

/** 服务未运行时的醒目保活引导横幅：粉桃色警告样式，引导用户开启并做保活设置。 */
@Composable // 标记为 Composable
private fun KeepAliveBanner(onClick: () -> Unit) { // 保活引导横幅
    val dark = isSystemInDarkTheme() // 深色模式判断
    Surface( // 横幅容器
        color = if (dark) Color(0xFF5D1F10) else WarningContainer, // 粉桃色背景（深色模式适配）
        shape = RoundedCornerShape(16.dp), // 大圆角更柔和
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick) // 占满 + 整体可点击
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { // 内容列
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { // 标题行
                Icon( // 信息图标
                    Icons.Filled.Info, // 图标
                    contentDescription = null, // 无障碍描述
                    tint = if (dark) Color(0xFFFFB59D) else OnWarningContainer, // 前景色（深色适配）
                    modifier = Modifier.size(20.dp) // 尺寸
                )
                Text( // 标题
                    "广告跳过服务未运行", // 文案
                    fontSize = 15.sp, // 字号
                    fontWeight = FontWeight.Bold, // 加粗
                    color = if (dark) Color(0xFFFFB59D) else OnWarningContainer // 前景色（深色适配）
                )
            }
            Text( // 说明
                "服务可能被系统回收。建议：最近任务给小狐加锁、允许后台活动与自启动。点击前往开启。", // 文案
                fontSize = 13.sp, // 字号
                color = if (dark) Color(0xFFFFD6CC) else OnWarningContainer, // 前景色（深色适配）
                lineHeight = 18.sp // 行高
            )
        }
    }
}

/**
 * 通知访问权限未授权时的醒目引导横幅（§10.3）：粉桃色警告样式，与 KeepAliveBanner 同款 v5 设计语言。
 *
 * 文案强调两点：① 通知管理是新核心功能（营销推送过滤）；② 授权入口在系统"通知使用权"页。
 * 点击整体跳转系统设置；授权返回后 ON_RESUME 刷新，横幅自动替换为总开关卡片。
 */
@Composable // 标记为 Composable
private fun NotifPermissionBanner(onClick: () -> Unit) { // 通知权限引导横幅
    val dark = isSystemInDarkTheme() // 深色模式判断
    Surface( // 横幅容器
        color = if (dark) Color(0xFF5D1F10) else WarningContainer, // 粉桃色背景（深色模式适配，与 KeepAliveBanner 一致）
        shape = RoundedCornerShape(16.dp), // 大圆角
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick) // 占满 + 整体可点击
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { // 内容列
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { // 标题行
                Icon( // 信息图标
                    Icons.Filled.Notifications, // 通知图标
                    contentDescription = null, // 无障碍描述留空
                    tint = if (dark) Color(0xFFFFB59D) else OnWarningContainer, // 前景色（深色适配）
                    modifier = Modifier.size(20.dp) // 尺寸
                )
                Text( // 标题
                    "通知管理未开启", // 文案
                    fontSize = 15.sp, // 字号
                    fontWeight = FontWeight.Bold, // 加粗
                    color = if (dark) Color(0xFFFFB59D) else OnWarningContainer // 前景色（深色适配）
                )
            }
            Text( // 说明
                "授权通知使用权后，可自动过滤营销推送并统计通知情况。" + // 功能价值
                        "所有内容仅本地处理，绝不上传。点击前往开启。", // 隐私承诺 + 行动引导
                fontSize = 13.sp, // 字号
                color = if (dark) Color(0xFFFFD6CC) else OnWarningContainer, // 前景色（深色适配）
                lineHeight = 18.sp // 行高
            )
        }
    }
}

/** 后台保活提示项：圆形序号徽章 + 提示文字。 */
@Composable // 标记为 Composable
private fun KeepAliveTip(index: String, text: String) { // 保活提示项
    Row( // 横向布局
        verticalAlignment = Alignment.CenterVertically, // 垂直居中
        horizontalArrangement = Arrangement.spacedBy(8.dp) // 水平间距
    ) {
        Box( // 序号徽章
            Modifier.size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape), // 圆形主色背景
            contentAlignment = Alignment.Center // 居中
        ) {
            Text( // 序号文字
                index, // 序号
                fontSize = 10.sp, // 小号字
                fontWeight = FontWeight.Bold, // 加粗
                color = MaterialTheme.colorScheme.onPrimary // 前景色
            )
        }
        Text( // 提示文字
            text, // 文案
            fontSize = 12.sp, // 字号
            color = MaterialTheme.colorScheme.onSurface // 文字色
        )
    }
}

/**
 * 电池优化豁免引导项（§5.43）：圆形序号徽章 + 文案 + 一键豁免按钮/状态回显。
 *
 * 背景：ColorOS 夜间会把无障碍服务从启用列表移除（2026-09-28/29 日志实录：凌晨 6 点
 * 服务断开，用户次日亮屏手动恢复），进程本身未被杀（看门狗 WorkManager 持续在跑）。
 * 双进程互相拉活、无声音乐等"拉活进程"类手段对此无效，真正有效的系统级手段是
 * 电池优化豁免（Doze/待机白名单）——参考 GKD/李跳跳同款工具的标准做法。
 *
 * 交互：
 * - 未豁免：右侧显示"去设置"按钮，点击弹出系统确认弹窗
 *   （ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS，一步完成，优于纯文字引导）；
 * - 已豁免：右侧显示绿色"已豁免"文字，告知用户无需重复操作；
 * - 从系统弹窗返回（ON_RESUME）时自动刷新豁免状态。
 * - 部分ROM拦截该弹窗时兜底跳转电池优化白名单列表页（ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS）。
 */
@Composable // 标记为 Composable
private fun BatteryOptimizeTip() { // 电池优化豁免引导项（保活提示 2）
    val context = LocalContext.current // 取当前上下文（查豁免状态/发意图）
    val pm = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager } // 电源管理器（懒取一次）
    // 豁免状态：初始查询一次，ON_RESUME（从系统弹窗返回）时刷新
    var ignored by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName)) } // 豁免状态
    val lifecycleOwner = LocalLifecycleOwner.current // 取当前生命周期属主（页面级，ON_RESUME 监听）
    DisposableEffect(lifecycleOwner) { // 生命周期绑定（属主变化时重建观察者）
        val observer = LifecycleEventObserver { _, event -> // 生命周期事件观察者
            if (event == Lifecycle.Event.ON_RESUME) { // 页面回到前台（从系统设置弹窗返回）
                ignored = pm.isIgnoringBatteryOptimizations(context.packageName) // 刷新豁免状态
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer) // 注册观察者
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) } // 离开组合时移除观察者
    }
    Row( // 横向布局
        verticalAlignment = Alignment.CenterVertically, // 垂直居中
        horizontalArrangement = Arrangement.spacedBy(8.dp) // 水平间距
    ) {
        Box( // 序号徽章（与 KeepAliveTip 同款样式）
            Modifier.size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape), // 圆形主色背景
            contentAlignment = Alignment.Center // 居中
        ) {
            Text( // 序号文字
                "2", // 序号
                fontSize = 10.sp, // 小号字
                fontWeight = FontWeight.Bold, // 加粗
                color = MaterialTheme.colorScheme.onPrimary // 前景色
            )
        }
        Text( // 提示文字（占满剩余宽度，与右侧按钮对齐）
            "电池优化豁免（允许后台运行，防夜间服务被移除）", // 文案
            fontSize = 12.sp, // 字号
            color = MaterialTheme.colorScheme.onSurface, // 文字色
            modifier = Modifier.weight(1f) // 占满剩余宽度
        )
        if (ignored) { // 已豁免：绿色状态文字，无需再操作
            Text( // 状态文字
                "已豁免", // 文案
                fontSize = 11.sp, // 字号
                fontWeight = FontWeight.Bold, // 加粗
                color = Color(0xFF2E7D32) // 绿色（深浅色模式下均可读）
            )
        } else { // 未豁免：显示一键设置按钮
            androidx.compose.material3.TextButton( // 文字按钮（轻量，不抢视觉）
                onClick = { // 点击发起豁免
                    try { // 优先系统确认弹窗（一步完成）
                        val intent = Intent( // 构造豁免请求意图
                            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, // 动作：请求豁免
                            Uri.parse("package:${context.packageName}") // 数据：指定小狐包名
                        )
                        context.startActivity(intent) // 弹出系统确认弹窗
                    } catch (e: Exception) { // 部分 ROM 拦截该弹窗
                        Logger.w("电池豁免弹窗拉起失败，回退白名单列表页", e) // 记录失败
                        try { // 兜底：跳电池优化白名单列表页（用户手动找到小狐勾选）
                            context.startActivity( // 发起列表页意图
                                Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) // 动作：白名单列表
                            )
                        } catch (ignoredEx: Exception) { // 列表页也拉不起来
                            Logger.w("电池优化白名单页也拉起失败", ignoredEx) // 记录失败
                            android.widget.Toast.makeText( // 主线程 Toast 提示用户
                                context, // 上下文
                                "请到 系统设置 → 电池 → 更多 设置小狐为不允许优化", // 兜底文字引导
                                android.widget.Toast.LENGTH_SHORT // 短时展示
                            ).show() // 显示
                        }
                    }
                }
            ) {
                Text( // 按钮文字
                    "去设置", // 文案
                    fontSize = 11.sp, // 字号
                    fontWeight = FontWeight.Bold // 加粗
                )
            }
        }
    }
}

/** 分区标题：primary 色、12sp 粗体小标题，用于卡片上方分组提示。 */
@Composable // 标记为 Composable
private fun SectionTitle(text: String) { // 分区标题
    Text( // 文本
        text = text, // 文案
        fontSize = 12.sp, // 字号
        fontWeight = FontWeight.Bold, // 加粗
        color = MaterialTheme.colorScheme.primary, // 主色
        modifier = Modifier.padding(start = 4.dp) // 左间距
    )
}

/** 设置卡片容器：surface 色圆角（12dp）Surface，包裹一组设置项。 */
@Composable // 标记为 Composable
private fun SettingsCard(content: @Composable () -> Unit) { // 卡片容器
    Surface( // Surface 容器
        modifier = Modifier.fillMaxWidth(), // 占满
        shape = RoundedCornerShape(12.dp), // 圆角
        color = MaterialTheme.colorScheme.surface // surface 色
    ) {
        Column { content() } // 纵向包裹内容
    }
}

/** 卡片内分隔线：1dp 高、surfaceVariant 色，分隔卡片内的相邻设置项。 */
@Composable // 标记为 Composable
private fun CardDivider() { // 分隔线
    Box( // 容器
        Modifier
            .fillMaxWidth() // 占满
            .height(1.dp) // 高度
            .background(MaterialTheme.colorScheme.surfaceVariant) // 背景色
    )
}

/**
 * 开关设置项：图标徽章 + 标题/副标题 + 右侧 Switch。
 *
 * @param icon 左侧图标。
 * @param iconBg 图标徽章背景色。
 * @param iconTint 图标徽章前景色。
 * @param title 主标题。
 * @param subtitle 副标题（描述）。
 * @param checked 开关是否选中。
 * @param onCheckedChange 开关切换回调。
 */
@Composable // 标记为 Composable
private fun ToggleItem( // 开关设置项
    icon: ImageVector, // 图标
    iconBg: androidx.compose.ui.graphics.Color, // 背景色
    iconTint: androidx.compose.ui.graphics.Color, // 前景色
    title: String, // 标题
    subtitle: String, // 副标题
    checked: Boolean, // 状态
    onCheckedChange: (Boolean) -> Unit // 切换回调
) {
    Row( // 横向布局
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), // 内边距
        verticalAlignment = Alignment.CenterVertically // 垂直居中
    ) {
        IconBadge(icon, iconBg, iconTint) // 图标徽章
        Spacer(Modifier.size(10.dp)) // 间距
        Column(Modifier.weight(1f)) { // 文本列
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium) // 标题
            Text(subtitle, fontSize = 11.sp, // 副标题
                color = MaterialTheme.colorScheme.onSurfaceVariant) // 次要色
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange) // 开关
    }
}

/**
 * 点击设置项：图标徽章 + 标题/副标题，整行可点击跳转。
 *
 * @param icon 左侧图标。
 * @param iconBg 图标徽章背景色。
 * @param iconTint 图标徽章前景色。
 * @param title 主标题。
 * @param subtitle 副标题（描述）。
 * @param onClick 整行点击回调。
 */
@Composable // 标记为 Composable
private fun ClickItem( // 点击设置项
    icon: ImageVector, // 图标
    iconBg: androidx.compose.ui.graphics.Color, // 背景色
    iconTint: androidx.compose.ui.graphics.Color, // 前景色
    title: String, // 标题
    subtitle: String, // 副标题
    onClick: () -> Unit // 点击回调
) {
    Row( // 横向布局
        Modifier.fillMaxWidth().clickable(onClick = onClick) // 整行点击
            .padding(horizontal = 14.dp, vertical = 12.dp), // 内边距
        verticalAlignment = Alignment.CenterVertically // 垂直居中
    ) {
        IconBadge(icon, iconBg, iconTint) // 图标徽章
        Spacer(Modifier.size(10.dp)) // 间距
        Column(Modifier.weight(1f)) { // 文本列
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium) // 标题
            Text(subtitle, fontSize = 11.sp, // 副标题
                color = MaterialTheme.colorScheme.onSurfaceVariant) // 次要色
        }
    }
}

/**
 * 图标徽章：30dp 圆角方块包裹 18dp 图标，用于设置项左侧视觉标识。
 *
 * @param icon 徽章内图标。
 * @param bg 徽章背景色。
 * @param tint 图标着色。
 */
@Composable // 标记为 Composable
private fun IconBadge( // 图标徽章
    icon: ImageVector, // 图标
    bg: androidx.compose.ui.graphics.Color, // 背景色
    tint: androidx.compose.ui.graphics.Color // 前景色
) {
    Box( // 容器
        Modifier.size(30.dp).background(bg, RoundedCornerShape(8.dp)), // 圆角背景
        contentAlignment = Alignment.Center // 居中
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp)) // 图标
    }
}
