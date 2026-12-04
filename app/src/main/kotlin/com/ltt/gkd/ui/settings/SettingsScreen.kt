package com.ltt.gkd.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import com.ltt.gkd.BuildConfig
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.ui.theme.AccentBlue
import com.ltt.gkd.ui.theme.AccentOrange
import com.ltt.gkd.ui.theme.WarningContainer
import com.ltt.gkd.ui.theme.OnWarningContainer
import com.ltt.gkd.ui.theme.BlueBadgeBg
import com.ltt.gkd.ui.theme.OrangeBadgeBg
import com.ltt.gkd.ui.theme.DarkBlueBadgeBg
import com.ltt.gkd.ui.theme.DarkOrangeBadgeBg
import com.ltt.gkd.ui.theme.DarkAccentBlue
import com.ltt.gkd.ui.theme.DarkAccentOrange
import androidx.compose.foundation.isSystemInDarkTheme
import com.ltt.gkd.util.Logger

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
    onOpenNotifications: () -> Unit = {}, // 打开通知管理页（§10.3）
    onOpenListenerHealth: () -> Unit = {}, // 打开服务健康页（P0：最近连接/断连/一键重绑）
    postNotifGranted: Boolean = true, // 系统通知权限（POST_NOTIFICATIONS）是否可用
    onRequestPostNotif: () -> Unit = {}, // 请求系统通知权限
    onOpenKeepAliveGuide: () -> Unit = {} // 打开保活体检引导页（2026-11-19）
) {
    val vm = remember(settings) { SettingsViewModel(settings) } // R-M10：页面状态/动作统一由 ViewModel 承担
    DisposableEffect(vm) { onDispose { vm.close() } } // 页面销毁时取消 ViewModel 自建作用域
    // 关闭通知过滤时需要立即收尾（撤销常驻告警 + 取消闹钟），故本页需要 Context
    val ctx = LocalContext.current // 当前上下文（applicationContext 由被调方自行取用）
    val sub by vm.subscriptionEnabled.collectAsState(initial = false) // 订阅开关
    val skipNoti by vm.skipNotificationEnabled.collectAsState(initial = false) // 跳过通知
    val notiMgr by vm.notificationEnabled.collectAsState(initial = false) // 通知管理总开关（§10.3）
    val keepAliveAlways by vm.keepAliveAlways.collectAsState(initial = false) // 常驻保活开关（§5.59 P2，默认关）
    val automationFallback by vm.automationFallbackEnabled.collectAsState(initial = false) // S4 无无障碍兜底（默认关）
    val newSkipEngine by vm.newSkipEngine.collectAsState(initial = true) // 新版跳过引擎（默认开）
    val sceneSwitchRecovery by vm.sceneSwitchRecovery.collectAsState(initial = true) // 新版掉线恢复（默认开）
    val deviceId by vm.deviceId.collectAsState(initial = "") // 设备 ID
    val verboseLog by vm.logEnabled.collectAsState(initial = false) // 详细日志（V/D）

    // ---- 文本输入框：用本地状态保证输入流畅，避免 Flow 异步回写导致光标跳开头 ----
    var localSubInterval by remember { mutableStateOf("24") } // 更新间隔本地状态
    var localGhToken by remember { mutableStateOf("") } // Token 本地状态
    var localGistId by remember { mutableStateOf("") } // Gist ID 本地状态
    // 首次加载从 Flow 同步初始值到本地状态
    // 三个 Flow 各自常驻收集：collect 永不返回，串在同一个 LaunchedEffect 里会让后两个永远读不到初值
    LaunchedEffect(Unit) { // 组件首次挂载时执行
        vm.subscriptionIntervalHours.collect { localSubInterval = it.toString() } // 同步间隔
    }
    LaunchedEffect(Unit) { // 独立收集，避免被前一个 Flow 阻塞
        vm.githubToken.collect { localGhToken = it } // 同步 Token
    }
    LaunchedEffect(Unit) { // 独立收集，避免被前一个 Flow 阻塞
        vm.gistId.collect { localGistId = it } // 同步 Gist ID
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
        Text(
            "设置",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 2.dp)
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
                title = "无障碍服务",
                subtitle = if (serviceOn) "服务运行中" else "未运行，点击前往系统设置开启", // 副标题（整行可点）
                checked = serviceOn, // 开关状态
                onCheckedChange = { onOpenAccessibility() }, // 点击开关跳转
                onRowClick = { onOpenAccessibility() } // 整行可点，避免只有开关响应
            )
            CardDivider() // 分隔线
            ToggleItem( // OCR 兜底
                icon = Icons.Filled.QrCodeScanner, // 扫码图标
                iconBg = if (dark) DarkBlueBadgeBg else BlueBadgeBg, // 蓝色徽章背景（深色适配）
                iconTint = if (dark) DarkAccentBlue else AccentBlue, // 蓝色前景（深色适配）
                title = "OCR 兜底",
                // 2026-11-19：为降低被厂商判定为"高危无障碍工具"的概率，已永久关闭截图能力
                // （canTakeScreenshot），OCR 因此不可用；如实告知而不是留一个无效开关
                subtitle = "已为保活稳定性关闭（需要无障碍截图能力）",
                checked = false, // 无截图能力，恒为关
                onCheckedChange = { v -> vm.setOcrEnabled(v) }, // 保留回调以便将来恢复能力时直接生效
                enabled = false // 置灰，避免用户以为能开
            )
            CardDivider() // 分隔线
            ToggleItem( // 详细日志（V/D）
                icon = Icons.Filled.Info, // 信息图标
                iconBg = MaterialTheme.colorScheme.secondaryContainer, // 次容器色
                iconTint = MaterialTheme.colorScheme.onSecondaryContainer, // 次容器前景
                title = "详细日志",
                subtitle = "记录 V/D 调试日志；日常关闭可减少日志量与耗电",
                checked = verboseLog, // 开关状态
                onCheckedChange = { v -> // 切换即生效
                    Logger.refresh(v) // 立即影响当前进程的 V/D 输出
                    vm.setLogEnabled(v) // ViewModel 异步持久化
                }
            )
            CardDivider() // 分隔线
            ToggleItem( // 跳过通知
                icon = Icons.Filled.Notifications, // 通知图标
                iconBg = MaterialTheme.colorScheme.primaryContainer, // 主容器色
                iconTint = MaterialTheme.colorScheme.primary, // 主色
                title = "跳过通知",
                subtitle = "成功跳过时在通知栏提示",
                checked = skipNoti, // 开关状态
                onCheckedChange = { v -> vm.setSkipNotificationEnabled(v) } // ViewModel 异步保存
            )
            CardDivider() // 分隔线
            // 日志：纯入口项，点击进入日志查看页（记录始终开启，无需开关）
            ClickItem( // 点击设置项
                icon = Icons.AutoMirrored.Filled.Article, // 文章图标
                iconBg = if (dark) DarkOrangeBadgeBg else OrangeBadgeBg, // 橙色背景（深色适配）
                iconTint = if (dark) DarkAccentOrange else AccentOrange, // 橙色前景（深色适配）
                title = "日志",
                subtitle = "查看运行日志",
                onClick = onOpenLogs // 点击进入日志查看页
            )
            CardDivider() // 分隔线
            ClickItem( // 应用白名单项
                icon = Icons.Filled.Checklist, // 清单图标
                iconBg = MaterialTheme.colorScheme.secondaryContainer, // 次容器色
                iconTint = MaterialTheme.colorScheme.onSecondaryContainer, // 次容器前景
                title = "应用白名单",
                subtitle = "管理不执行跳过的应用",
                onClick = onOpenWhitelist // 点击跳转
            )
            CardDivider() // 分隔线
            ClickItem( // 应用打开记录项
                icon = Icons.Filled.History, // 历史图标
                iconBg = MaterialTheme.colorScheme.tertiaryContainer, // 第三容器色
                iconTint = MaterialTheme.colorScheme.onTertiaryContainer, // 第三容器前景
                title = "应用打开记录",
                subtitle = "查看各应用打开与跳过结果",
                onClick = onOpenLaunchHistory // 点击跳转
            )
        }

        // ---------- 通知管理（§10.3 第二核心功能） ----------
        SectionTitle("通知管理") // 分区标题
        if (!postNotifGranted) { // 系统通知权限被拒：掉线告警与跳过提示都无法显示
            SettingsCard { // 卡片容器
                ClickItem( // 权限引导行
                    icon = Icons.Filled.Notifications, // 通知图标
                    iconBg = MaterialTheme.colorScheme.errorContainer, // 错误容器色，提示需处理
                    iconTint = MaterialTheme.colorScheme.onErrorContainer, // 错误容器前景
                    title = "系统通知权限未开启",
                    subtitle = "掉线提醒与跳过提示将无法弹出，点击开启（不影响广告跳过）",
                    onClick = onRequestPostNotif // 触发系统权限请求
                )
            }
            Spacer(Modifier.height(8.dp)) // 与下一卡片间距
        }
        if (notifGranted) { // 已授权：总开关 + 管理页入口
            SettingsCard { // 卡片容器
                val dark = isSystemInDarkTheme() // 判断当前是否深色模式
                ToggleItem( // 通知管理总开关
                    icon = Icons.Filled.Notifications, // 通知图标
                    iconBg = if (dark) DarkBlueBadgeBg else BlueBadgeBg, // 蓝色徽章背景（深色适配）
                    iconTint = if (dark) DarkAccentBlue else AccentBlue, // 蓝色前景（深色适配）
                    title = "通知管理",
                    subtitle = if (notiMgr) "过滤开启中" else "已授权，过滤未开启", // 副标题（授权与开关状态分开表达）
                    checked = notiMgr, // 开关状态
                    // 关闭时立即收尾：告警是不可滑除的常驻通知，靠兜底路径最长要等
                    // 30 分钟后的闹钟才会撤销，用户会以为"关了没用"
                    onCheckedChange = { v ->
                        vm.setNotificationManagerEnabled(v) // 直接写开关（已授权无需跳转）
                        if (!v) {
                            com.ltt.gkd.notification.health.ListenerHealthCoordinator
                                .onFeatureDisabled(ctx.applicationContext) // 撤销常驻告警 + 取消闹钟
                        }
                    }
                )
                CardDivider() // 分隔线
                ClickItem( // 过滤详情页入口
                    icon = Icons.Filled.History, // 历史图标
                    iconBg = MaterialTheme.colorScheme.secondaryContainer, // 次容器色
                    iconTint = MaterialTheme.colorScheme.onSecondaryContainer, // 次容器前景
                    title = "过滤详情", // 标题（§5.46 改名）
                    subtitle = "拦截模式与过滤规则",
                    onClick = onOpenNotifications // 打开过滤详情页
                )
                CardDivider() // 分隔线
                ClickItem( // 服务健康入口（P0）
                    icon = Icons.Filled.Shield, // 盾牌图标
                    iconBg = if (dark) DarkOrangeBadgeBg else OrangeBadgeBg, // 橙色背景（深色适配）
                    iconTint = if (dark) DarkAccentOrange else AccentOrange, // 橙色前景（深色适配）
                    title = "服务健康",
                    subtitle = "最近连接、断连原因与一键重绑",
                    onClick = onOpenListenerHealth // 打开健康页
                )
            }
        } else { // 未授权：醒目引导横幅（复用保活横幅的警告样式，v5 设计语言）
            NotifPermissionBanner(onClick = onOpenNotifPermission) // 点击跳系统"通知使用权限"页
        }

        // ---------- 后台保活引导 ----------
        SectionTitle("后台保活") // 分区标题
        // 保活体检入口（2026-11-19）：把浏览器式长文收敛成"逐项检查 + 一键直达"
        SettingsCard { // 入口卡片
            Row(
                Modifier.fillMaxWidth().clickable { onOpenKeepAliveGuide() }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Checklist, contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("保活体检", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "无障碍 / 通知使用权 / 电池 / 自启动逐项检查，一键直达系统页",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        // 机型自适应保活指引（2026-10-15）：按 Build.MANUFACTURER 识别品牌，
        // 提示 3/4 由写死的 ColorOS 路径改为当前机型的厂商专属路径（参考 GKD 分厂商指引）
        val keepAliveProfile = com.ltt.gkd.service.KeepAliveProfiles.current() // 当前机型品牌保活档案
        SettingsCard { // 卡片容器
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { // 内容列
                Text( // 说明文字
                    "为避免服务被系统回收导致偶发漏跳，建议优先完成第 1 步；仅当仍偶发被杀时，再按需补充第 2、3 步。" +
                        "若凌晨仍被杀，请务必完成第 4 步（${keepAliveProfile.brandName} 的私有省电机制不受电池豁免覆盖）。", // 文案（§10.6 P0-3 补充凌晨被杀指引，品牌名动态注入）
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                KeepAliveTip("1", "最近任务界面给小狐加锁（下拉锁定，防一键清理）") // 保活提示 1（首推，成本最低）
                BatteryOptimizeTip() // 保活提示 2：电池优化豁免（§5.43 一键设置，带状态回显）
                KeepAliveTip("3", keepAliveProfile.tips.getOrElse(0) { "" }) // 保活提示 3：品牌自适应·自启动路径
                // §10.6 P0-3：厂商私有省电机制（ColorOS 应用速冻 / MIUI 省电策略 / 三星深度休眠等）
                // 不受标准电池豁免覆盖，是凌晨 3-6 点进程被杀的元凶，指引随品牌动态输出
                KeepAliveTip("4", keepAliveProfile.tips.getOrElse(1) { "" }) // 保活提示 4：品牌自适应·凌晨被杀专项
                CardDivider() // 分隔线（提示与开关区）
                Row(verticalAlignment = Alignment.CenterVertically) { // 常驻保活开关行（§5.63 起默认开启）
                    Column(Modifier.weight(1f)) { // 文本列
                        Text("常驻保活", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("默认开启：前台服务常态驻留（通知栏多一条静默项），显著降低被清理器/主题引擎击杀概率；关闭后仅在掉绑空窗期临时驻留", fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = keepAliveAlways, onCheckedChange = { // 常驻开关
                        vm.setKeepAliveAlways(it) // ViewModel 异步保存并拉起保活服务
                    })
                }
                CardDivider() // 分隔线（常驻保活 / 无无障碍兜底）
                Row(verticalAlignment = Alignment.CenterVertically) { // S4 无无障碍兜底开关行（默认关闭）
                    Column(Modifier.weight(1f)) { // 文本列
                        Text("无无障碍兜底（实验）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "无障碍掉绑期间通过 Shizuku 的 UiAutomation 临时接管；需要 Shizuku 授权，默认关闭。" +
                                "无障碍恢复后立即交还，不影响正常跳过",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = automationFallback, onCheckedChange = { // 兜底通道开关
                        vm.setAutomationFallbackEnabled(it) // ViewModel 异步保存，编排器响应式接管
                    })
                }
                CardDivider() // 分隔线（无无障碍兜底 / 新版跳过引擎）
                Row(verticalAlignment = Alignment.CenterVertically) { // 新版跳过引擎开关行（默认开启）
                    Column(Modifier.weight(1f)) { // 文本列
                        Text("新版跳过引擎", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "只查找跳过按钮本身，不再遍历整个页面；可识别倒计时数字与只有描述的按钮，确认无误才点击。" +
                                "关闭即回到旧引擎，下次服务重连生效",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = newSkipEngine, onCheckedChange = { vm.setNewSkipEngine(it) })
                }
                CardDivider() // 分隔线（新版跳过引擎 / 新版掉线恢复）
                Row(verticalAlignment = Alignment.CenterVertically) { // 新版掉线恢复开关行（默认开启）
                    Column(Modifier.weight(1f)) { // 文本列
                        Text("新版掉线恢复", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "无障碍被系统移除后，只要切到其他应用就立即恢复，不再等待退避。" +
                                "关闭即回到旧逻辑（只在离开设置/银行等页面时立即恢复）",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = sceneSwitchRecovery, onCheckedChange = { vm.setSceneSwitchRecovery(it) })
                }
            }
        }

        // ---------- 规则订阅（折叠卡片） ----------
        SectionTitle("规则订阅") // 分区标题
        SettingsCard { // 卡片容器
            Row( // 标题行（可点击展开）
                Modifier.fillMaxWidth().clickable { subExpanded = !subExpanded }.padding(14.dp), // 占满、点击切换、内边距
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon( // 同步图标
                    Icons.Filled.Sync, contentDescription = null, // 无障碍描述留空
                    tint = MaterialTheme.colorScheme.primary // 主色
                )
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f)) { // 文本列
                    Text("自动更新", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (sub) "自动更新：每${localSubInterval}小时" else "已关闭", // 状态文案
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon( // 展开/收起图标
                    if (subExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, // 切换图标
                    contentDescription = if (subExpanded) "收起" else "展开", // 无障碍描述
                    tint = MaterialTheme.colorScheme.outline
                )
            }
            if (subExpanded) { // 展开时显示
                CardDivider() // 分隔线
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { // 内容列
                    // 提示：订阅源改到「规则 → 订阅」页统一管理
                    Surface( // 提示横幅
                        color = MaterialTheme.colorScheme.primaryContainer, // 主容器色
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth() // 占满
                    ) {
                        Row( // 横向布局
                            Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon( // 信息图标
                                Icons.Filled.Info, contentDescription = null, // 无障碍描述留空
                                tint = MaterialTheme.colorScheme.primary, // 主色
                                modifier = Modifier.size(18.dp) // 尺寸
                            )
                            Text( // 引导文案
                                "订阅源请在「规则 → 订阅」页添加与管理；此处仅设置自动更新策略",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer // 主容器前景色
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) { // 自动更新开关行
                        Column(Modifier.weight(1f)) { // 文本列
                            Text("自动更新", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("按间隔后台同步所有启用的订阅源", fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = sub, onCheckedChange = { // 自动更新开关
                            vm.setSubscriptionEnabled(it) // ViewModel 异步保存
                        })
                    }
                    OutlinedTextField( // 更新间隔输入框
                        value = localSubInterval, // 本地状态值
                        onValueChange = { v -> // 输入回调
                            localSubInterval = v // 立即更新本地状态
                            v.toIntOrNull()?.takeIf { it > 0 }?.let { n -> // 仅正整数
                                vm.saveSubscriptionInterval(n.toString()) // ViewModel 校验并异步保存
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
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Shield, contentDescription = null, // 盾牌图标
                    tint = MaterialTheme.colorScheme.primary) // 主色
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f)) { // 文本列
                    Text("设备 ID", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "上传规则标识与 GitHub 配置",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon( // 展开/收起图标
                    if (contribExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, // 切换图标
                    contentDescription = if (contribExpanded) "收起" else "展开", // 无障碍描述
                    tint = MaterialTheme.colorScheme.outline
                )
            }
            if (contribExpanded) { // 展开时显示详情
                CardDivider() // 分隔线
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { // 详情列
                    Row(verticalAlignment = Alignment.CenterVertically) { // 设备 ID 值行
                        Column(Modifier.weight(1f)) { // 文本列
                            Text("设备 ID", fontSize = 11.sp, // 标签
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text( // 设备 ID 值
                                deviceId.ifEmpty { "（上传规则时自动生成）" }, // 空时提示
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium // 中粗体
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { // Token 列
                        Text("GitHub Token", fontSize = 11.sp, // 标签
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField( // Token 输入框
                            value = localGhToken, // 本地状态值
                            onValueChange = { v -> // 输入回调
                                localGhToken = v // 立即更新本地状态
                                vm.saveGithubToken(v) // ViewModel 异步保存
                            },
                            placeholder = { Text("ghp_xxxxxxxx") }, // 占位
                            modifier = Modifier.fillMaxWidth(), // 占满
                            singleLine = true, // 单行
                            visualTransformation = PasswordVisualTransformation() // 密码掩码
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { // Gist ID 列
                        Text("Gist ID（上传后自动生成）", fontSize = 11.sp, // 标签
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField( // Gist ID 输入框
                            value = localGistId, // 本地状态值
                            onValueChange = { v -> // 输入回调
                                localGistId = v // 立即更新本地状态
                                vm.saveGistId(v) // ViewModel 异步保存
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
                            "Token 使用 Android Keystore + AES-GCM 加密，Gist 设为私有，仅本地存储",
                            fontSize = 10.sp, // 小字号
                            color = MaterialTheme.colorScheme.onSecondaryContainer, // 次容器前景
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        // ---------- 关于 ----------
        SectionTitle("关于") // 分区标题
        Text( // 版本号（D-M3：直接读 BuildConfig，避免硬编码漂移）
            "小狐 v${BuildConfig.VERSION_NAME}",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp)
        )
        Text( // 构建身份（D-M3：源码指纹/日期/序号可对回具体构建）
            "构建 ${BuildConfig.BUILD_DATE} · seq ${BuildConfig.BUILD_SEQ} · 源码 ${BuildConfig.BUILD_SOURCE_HASH}" +
                if (BuildConfig.BUILD_GIT_DIRTY) " · 未提交改动" else "",
            fontSize = 11.sp, // 更小字号
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 12.dp)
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
                Text(
                    "广告跳过服务未运行",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (dark) Color(0xFFFFB59D) else OnWarningContainer // 前景色（深色适配）
                )
            }
            Text( // 说明
                "服务可能被系统回收。建议：最近任务给小狐加锁、允许后台活动与自启动。点击前往开启。",
                fontSize = 13.sp,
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
                Text(
                    "通知管理未开启",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (dark) Color(0xFFFFB59D) else OnWarningContainer // 前景色（深色适配）
                )
            }
            Text( // 说明
                "授权通知使用权后，可自动过滤营销推送并统计通知情况。" + // 功能价值
                        "所有内容仅本地处理，绝不上传。点击前往开启。", // 隐私承诺 + 行动引导
                fontSize = 13.sp,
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
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box( // 序号徽章
            Modifier.size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape), // 圆形主色背景
            contentAlignment = Alignment.Center // 居中
        ) {
            Text( // 序号文字
                index, // 序号
                fontSize = 10.sp, // 小号字
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary
            )
        }
        Text( // 提示文字
            text,
            fontSize = 12.sp,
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
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box( // 序号徽章（与 KeepAliveTip 同款样式）
            Modifier.size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape), // 圆形主色背景
            contentAlignment = Alignment.Center // 居中
        ) {
            Text( // 序号文字
                "2", // 序号
                fontSize = 10.sp, // 小号字
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary
            )
        }
        Text( // 提示文字（占满剩余宽度，与右侧按钮对齐）
            "电池优化豁免（允许后台运行，防夜间服务被移除）",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface, // 文字色
            modifier = Modifier.weight(1f) // 占满剩余宽度
        )
        if (ignored) { // 已豁免：绿色状态文字，无需再操作
            Text( // 状态文字
                "已豁免",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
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
                    "去设置",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

/** 分区标题：primary 色、12sp 粗体小标题，用于卡片上方分组提示。 */
@Composable // 标记为 Composable
private fun SectionTitle(text: String) { // 分区标题
    Text( // 文本
        text = text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary, // 主色
        modifier = Modifier.padding(start = 4.dp) // 左间距
    )
}

/** 设置卡片容器：surface 色圆角（12dp）Surface，包裹一组设置项。 */
@Composable // 标记为 Composable
private fun SettingsCard(content: @Composable () -> Unit) { // 卡片容器
    Surface( // Surface 容器
        modifier = Modifier.fillMaxWidth(), // 占满
        shape = RoundedCornerShape(12.dp),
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
 * @param onRowClick 整行点击回调；为 null 时只有右侧开关可交互。
 */
@Composable // 标记为 Composable
private fun ToggleItem( // 开关设置项
    icon: ImageVector, // 图标
    iconBg: androidx.compose.ui.graphics.Color, // 背景色
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    subtitle: String,
    checked: Boolean, // 状态
    onCheckedChange: (Boolean) -> Unit, // 切换回调
    onRowClick: (() -> Unit)? = null, // 整行点击回调（默认无）
    enabled: Boolean = true // 是否可交互（无底层能力时置灰）
) {
    Row( // 横向布局
        Modifier.fillMaxWidth() // 占满
            .then(if (onRowClick != null) Modifier.clickable(onClick = onRowClick) else Modifier) // 有整行回调时才可点
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(icon, iconBg, iconTint) // 图标徽章
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) { // 文本列
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled) // 开关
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
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit // 点击回调
) {
    Row( // 横向布局
        Modifier.fillMaxWidth().clickable(onClick = onClick) // 整行点击
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(icon, iconBg, iconTint) // 图标徽章
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) { // 文本列
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    tint: androidx.compose.ui.graphics.Color
) {
    Box( // 容器
        Modifier.size(30.dp).background(bg, RoundedCornerShape(8.dp)), // 圆角背景
        contentAlignment = Alignment.Center // 居中
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp)) // 图标
    }
}
