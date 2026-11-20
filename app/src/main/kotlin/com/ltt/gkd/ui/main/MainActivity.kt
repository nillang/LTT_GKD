package com.ltt.gkd.ui.main

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ltt.gkd.App
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleRepository
import com.ltt.gkd.data.rule.RuleSet
import com.ltt.gkd.service.SubscriptionScheduler
import com.ltt.gkd.notification.service.FoxNotificationListener
import com.ltt.gkd.notification.ui.NotificationActivity
import com.ltt.gkd.notification.ui.NotificationRecordActivity
import com.ltt.gkd.service.SkipAccessibilityService
import com.ltt.gkd.ui.app.AppListActivity
import com.ltt.gkd.ui.history.HistoryScreen
import com.ltt.gkd.ui.health.ListenerHealthActivity
import com.ltt.gkd.ui.log.LogViewerActivity
import com.ltt.gkd.ui.launch.AppLaunchActivity
import com.ltt.gkd.ui.rule.RuleEditActivity
import com.ltt.gkd.ui.rule.RulesScreen
import com.ltt.gkd.ui.settings.SettingsScreen
import com.ltt.gkd.ui.theme.LTTGKDTheme
import com.ltt.gkd.util.CrashGuard
import com.ltt.gkd.util.globalAdapter
import com.ltt.gkd.util.launchSafe
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 应用主 Activity（单 Activity 架构）。
 *
 * 承载首页/规则/设置三个底部导航 Tab，以及跳过记录页的覆盖切换。
 * 通过 Compose 的 state 管理导航与页面切换，不引入 Navigation 组件，
 * 适合本应用体量小、页面简单的场景。无障碍服务状态在 ON_RESUME 时刷新。
 */
class MainActivity : ComponentActivity() { // 主 Activity，继承 ComponentActivity

    /** 最近一次从本应用跳转无障碍设置页的时间（elapsedRealtime，0=从未跳转）。 */
    private var a11ySettingsLaunchedAt = 0L

    private val repo: RuleRepository get() = App.get().repo // 规则仓库，使用全局共享单例

    override fun onCreate(savedInstanceState: Bundle?) { // Activity 创建回调
        super.onCreate(savedInstanceState) // 调用父类 onCreate
        setContent { // 设置 Compose 内容
            LTTGKDTheme { // 应用主题包裹
                val app = App.get() // 获取全局应用实例

                // 服务运行状态（ON_RESUME 时刷新）
                // 检测逻辑：优先检查系统设置中无障碍服务是否启用，再检查服务实例是否运行
                // 这样可避免应用崩溃后服务重启期间误显示"已关闭"
                var serviceOn by remember { // 声明可变状态 serviceOn
                    mutableStateOf(isAccessibilityEnabled()) // 初始值用系统设置状态判断
                }
                // 过渡态：用户刚从系统设置返回、系统还没完成绑定的窗口（vivo 实测 5-8 秒）。
                // 这段时间按钮不再显示"未开启"（会让人以为没开成功），而是"正在连接"。
                var servicePending by remember { mutableStateOf(false) }
                // 订阅服务实例的状态流，连接成功的瞬间立即把 UI 纠正为"运行中"。
                LaunchedEffect(Unit) {
                    SkipAccessibilityService.connected.collect { connectedNow ->
                        serviceOn = if (connectedNow) true else isAccessibilityEnabled()
                        if (connectedNow) servicePending = false // 绑定完成，退出过渡态
                    }
                }
                // §5.63 常驻保活默认开启：用户打开应用即拉起保活前台服务（前台 UI 拉 FGS 不受后台限制），
                // 让进程在无障碍正常时也有独立的 FGS 锚点，而不是只在掉绑空窗期才驻留
                LaunchedEffect(Unit) {
                    app.settings.keepAliveAlways.collect { alwaysOn ->
                        if (!alwaysOn) return@collect // 用户显式关闭则不拉起
                        runCatching {
                            val svc = Intent(this@MainActivity, com.ltt.gkd.service.KeepAliveService::class.java)
                            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
                        }.onFailure { com.ltt.gkd.util.Logger.w("常驻保活服务拉起失败，下次开机/掉绑时自动生效", it) }
                    }
                }
                // 通知访问权限状态（§10.3，ON_RESUME 刷新：从系统"通知使用权"授权页返回即更新设置页横幅）
                var notifGranted by remember { // 声明可变状态 notifGranted
                    mutableStateOf(FoxNotificationListener.isPermissionGranted(this@MainActivity)) // 初始检测
                }
                // 系统通知权限（Android 13+ POST_NOTIFICATIONS）：掉线告警/跳过提示依赖它
                var postNotifGranted by remember { mutableStateOf(hasPostNotificationPermission()) } // 初始检测
                val postNotifLauncher = rememberLauncherForActivityResult( // 系统权限请求器
                    ActivityResultContracts.RequestPermission() // 契约：请求单个运行时权限
                ) { granted -> // 结果回调
                    postNotifGranted = granted // 刷新状态
                    if (!granted) toast("通知权限未开启：掉线提醒与跳过提示将无法显示") // 拒绝只影响提示，不阻断核心功能
                }
                LaunchedEffect(Unit) { // 仅在首次启动请求一次，避免每次启动骚扰
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !hasPostNotificationPermission() && !app.settings.notifPermissionAsked.first()
                    ) { // 未授权且从未请求过
                        app.settings.setNotifPermissionAsked(true) // 先落盘标记，防止进程重启后反复弹窗
                        postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) // 请求系统通知权限
                    }
                }
                val lifecycleOwner = LocalLifecycleOwner.current // 取当前生命周期所有者
                // 审查 P0-#21：轮询协程必须挂在组合作用域上（Activity 销毁即取消），
                // 且同一时刻最多一个。原实现用 appScope + 闭包持有组合局部 State，
                // 反复进出会叠加多个轮询，Activity 销毁后仍在写已废弃的状态。
                val uiScope = rememberCoroutineScope() // 组合作用域
                // 用 AtomicReference 而不是 mutableStateOf<Job?>：Job 变化不需要触发重组
                val a11yPollJob = remember { java.util.concurrent.atomic.AtomicReference<Job?>(null) }
                // 首装引导（方案 2026-11-19）：首次启动自动进入保活体检一次，打开即落盘标记；
                // 之后从设置页「保活体检」随时进入，不再自动打扰
                LaunchedEffect(Unit) {
                    if (app.settings.keepAliveGuideDone.first()) return@LaunchedEffect
                    app.settings.setKeepAliveGuideDone(true)
                    runCatching {
                        startActivity(
                            Intent(this@MainActivity, com.ltt.gkd.ui.guide.KeepAliveGuideActivity::class.java)
                        )
                    }.onFailure { com.ltt.gkd.util.Logger.d("保活体检引导打开失败", it) }
                }
                DisposableEffect(lifecycleOwner) { // 注册生命周期副作用
                    val observer = LifecycleEventObserver { _, e -> // 创建事件观察者
                        if (e == Lifecycle.Event.ON_RESUME) { // 当事件为 ON_RESUME
                            serviceOn = isAccessibilityEnabled() // 刷新服务运行状态
                            // 快速识别（2026-11-19）：系统写 Secure 与绑定是异步的，vivo 实测返回后
                            // 需 5-8 秒才完成。旧实现 1s×6 次轮询容易整段落在绑定窗口内、全程显示"未开启"。
                            // 现在：刚从无障碍设置页返回时先进入"正在连接"过渡态 + 250ms 高频补查 10 秒。
                            val justReturned = a11ySettingsLaunchedAt > 0L
                            if (justReturned) a11ySettingsLaunchedAt = 0L // 只对紧接着的一次返回生效
                            if (!serviceOn) {
                                if (justReturned) servicePending = true // 不显示"未开启"，避免误判失败
                                a11yPollJob.getAndSet(uiScope.launch { // 取消上一轮并登记新任务，避免叠加
                                    repeat(40) { // 250ms × 40 = 10 秒
                                        delay(250L)
                                        if (isAccessibilityEnabled()) {
                                            serviceOn = true
                                            servicePending = false
                                            return@launch
                                        }
                                    }
                                    servicePending = false // 10 秒仍未开启：确实没开成功
                                })?.cancel() // 上一轮若还在跑则取消
                            } else {
                                servicePending = false // 已开启，无需过渡态
                            }
                            notifGranted = FoxNotificationListener.isPermissionGranted(this@MainActivity) // 刷新通知权限状态（§10.3）
                            postNotifGranted = hasPostNotificationPermission() // 刷新系统通知权限（用户可能从系统设置返回）
                            // 重新加载规则：重新读取设备应用列表，让"新安装应用"的规则从待激活状态自动进入生效列表
                            app.appScope.launch { repo.reload() } // 异步重载规则（含已安装应用过滤）
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer) // 注册观察者
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) } // 离开时移除观察者
                }
                // 无障碍开关的写入观察（2026-11-19）：vivo 在确认框点「允许」后由系统异步写 Secure，
                // ContentObserver 能在写入瞬间把 UI 切到"已开启"，比轮询快一个数量级（通常 <100ms）。
                DisposableEffect(Unit) {
                    val contentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(selfChange: Boolean, uri: Uri?) {
                            if (isAccessibilityEnabled()) {
                                serviceOn = true // 系统已写入：立即显示已开启（绑定完成由 connected 流接管）
                                servicePending = false
                            } else if (SkipAccessibilityService.instance == null) {
                                serviceOn = false // 用户主动关闭且无实例
                            }
                        }
                    }
                    val resolver = contentResolver
                    runCatching {
                        resolver.registerContentObserver(
                            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                            false,
                            contentObserver
                        )
                        resolver.registerContentObserver(
                            Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED),
                            false,
                            contentObserver
                        )
                    }.onFailure { com.ltt.gkd.util.Logger.d("无障碍设置观察注册失败，退回轮询", it) }
                    onDispose { runCatching { resolver.unregisterContentObserver(contentObserver) } }
                }

                // 订阅自动更新排程：开关或间隔变化时重新排程（启动时也会执行一次，确保排程存在）
                LaunchedEffect(Unit) { // 组件挂载即开始观察
                    combine( // 合并自动更新开关与间隔
                        app.settings.subscriptionEnabled, // 开关 Flow
                        app.settings.subscriptionIntervalHours // 间隔 Flow
                    ) { enabled, hours -> enabled to hours } // 任一变化都触发
                        .collect { SubscriptionScheduler.reschedule(this@MainActivity, app.settings) } // 重新排程/取消
                }

                var tab by remember { mutableIntStateOf(0) } // 当前选中的底部 Tab 索引
                var showHistory by remember { mutableStateOf(false) } // 是否覆盖显示跳过记录页

                // ---- 崩溃恢复提示：上次主线程崩溃/进程被系统杀死后，本次启动弹窗引导重开服务 ----
                var crashInfo by remember { mutableStateOf<String?>(null) } // 上次崩溃堆栈（null=无崩溃）
                LaunchedEffect(Unit) { // 组件挂载即检测
                    crashInfo = CrashGuard.consumeCrash(this@MainActivity) // 读取并清除崩溃标记
                }
                crashInfo?.let { _ -> // 存在崩溃标记时弹窗（堆栈内容已消费完毕，仅作存在性判断）
                    AlertDialog( // 提示弹窗
                        onDismissRequest = { crashInfo = null }, // 点外部关闭
                        title = { Text("小狐上次异常退出") },
                        text = { Text("应用可能被系统终止（崩溃或被清理），无障碍服务或已停止。\n请重新开启以确保广告跳过正常。") }, // 正文
                        confirmButton = { // 确认按钮
                            TextButton(onClick = { // 点击跳无障碍设置
                                crashInfo = null // 关闭弹窗
                                openA11ySettingsWithHint() // 带确认弹窗提示的跳转（vivo 直接返回会被判拒绝）
                            }) { Text("去开启") }
                        },
                        dismissButton = { // 取消按钮
                            TextButton(onClick = { crashInfo = null }) { Text("知道了") }
                        }
                    )
                }

                // ---- 导入/导出文件选择 ----
                val exportLauncher = rememberLauncherForActivityResult( // 创建导出文件选择器
                    ActivityResultContracts.CreateDocument("application/json") // 契约：新建 JSON 文档
                ) { uri: Uri? -> // 选择结果回调
                    if (uri != null) exportRules(uri) // 非 null 则执行导出
                }
                val importLauncher = rememberLauncherForActivityResult( // 创建导入文件选择器
                    ActivityResultContracts.OpenDocument() // 契约：打开文档
                ) { uri: Uri? -> // 选择结果回调
                    if (uri != null) importRules(uri) // 非 null 则执行导入
                }

                if (showHistory) { // 显示跳过记录页
                    BackHandler { showHistory = false } // 拦截系统返回键/侧滑：关闭历史页回首页，而非退出 Activity
                    HistoryScreen( // 挂载跳过记录页
                        history = app.history, // 传入跳过历史存储
                        totalSkipFlow = app.settings.totalSkipCount, // 传入累计跳过流
                        onBack = { showHistory = false } // 返回即关闭跳过记录页
                    )
                } else { // 否则显示主框架
                    Scaffold( // 使用 Scaffold 搭建骨架
                        containerColor = MaterialTheme.colorScheme.surface, // 背景色用 surface
                        bottomBar = { // 底部导航栏（胶囊形选中指示器）
                            PillBottomNavigation( // 自定义胶囊导航
                                selectedTab = tab, // 当前选中 Tab
                                onTabSelected = { tab = it }, // 切换 Tab 回调
                                items = listOf( // 导航项列表
                                    BottomNavItem( // 首页
                                        icon = Icons.Filled.Home, // 图标
                                        label = "首页" // 标签
                                    ),
                                    BottomNavItem( // 规则
                                        icon = Icons.AutoMirrored.Filled.List, // 图标
                                        label = "规则" // 标签
                                    ),
                                    BottomNavItem( // 设置
                                        icon = Icons.Filled.Settings, // 图标
                                        label = "设置" // 标签
                                    )
                                )
                            )
                        }
                    ) { inner -> // 内容区，inner 为底部栏占位
                        val totalSkip by app.settings.totalSkipCount // 收集累计跳过次数
                            .collectAsState(initial = 0) // 初始值为 0
                        // 累计拦截通知数（§10.3）：内存历史中拦截动作（静默/清除）的计数
                        val notifRecords by App.get().notificationStore.records.collectAsState() // 收集通知历史
                        val totalBlocked = notifRecords.count { // 只计拦截动作
                            it.action == com.ltt.gkd.notification.data.NotificationStore.ACTION_SILENCED || // 已静默
                                    it.action == com.ltt.gkd.notification.data.NotificationStore.ACTION_DISMISSED // 已清除
                        }
                        androidx.compose.foundation.layout.Box(Modifier.padding(inner)) { // 包一层 Box 并消化内边距
                            when (tab) { // 按 Tab 切换页面
                                0 -> HomeScreen( // 首页
                                    serviceOn = serviceOn, // 服务运行状态
                                    servicePending = servicePending, // 已开启但系统尚未绑定完成（过渡态）
                                    totalSkip = totalSkip, // 累计跳过次数
                                    totalBlocked = totalBlocked, // 累计拦截通知数（§10.4 任务⑥双支柱）
                                    onBlockedClick = { // 点击累计拦截 → 拦截记录页（§5.46：查看趋势图/拦截明细/静默来源）
                                        openActivitySafely( // 统一兜底：跳转失败给出提示
                                            NotificationRecordActivity::class.java, // 目标类
                                            "无法打开拦截记录页，请稍后重试" // 失败提示
                                        )
                                    },
                                    onToggleService = { // 点击电源按钮/去系统设置按钮
                                        openA11ySettingsWithHint() // 带确认弹窗提示的跳转，内部已兜底失败提示
                                    },
                                    onViewHistory = { showHistory = true }, // 查看历史按钮
                                    onResetTotal = { // 重置累计按钮
                                        app.appScope.launch { // 异步重置
                                            app.settings.resetTotalSkip() // 清零
                                            toast("累计跳过已清零") // 明确结果反馈，避免"点了没反应"
                                        }
                                    }
                                )
                                1 -> RulesScreen( // 规则页
                                    repo = repo, // 规则仓库
                                    settings = app.settings, // 设置存储
                                    subscriptions = app.subscriptions, // 订阅源存储（多源）
                                    onAddNew = { RuleEditActivity.start(this@MainActivity) }, // 新增规则
                                    onEditRule = { id -> // 编辑规则回调
                                        RuleEditActivity.start(this@MainActivity, id) // 跳转编辑页
                                    },
                                    onImport = { // 导入回调
                                        importLauncher.launch(arrayOf("application/json", "text/plain")) // 启动选择器，仅 JSON/文本
                                    },
                                    onImportFromText = { json -> importRulesFromText(json) }, // 粘贴 JSON 代码导入
                                    onExport = { // 导出回调
                                        exportLauncher.launch("ltt_rules_export.json") // 启动创建文档
                                    },
                                    onPreviewBuiltIn = { name -> repo.readBuiltInRaw(name) } // 预览内置规则
                                )
                                2 -> SettingsScreen( // 设置页
                                    settings = app.settings, // 设置存储
                                    serviceOn = serviceOn, // 服务状态
                                    onOpenAccessibility = { // 开启无障碍
                                        openA11ySettingsWithHint() // 带确认弹窗提示的跳转
                                    },
                                    onOpenLogs = { // 打开日志
                                        openActivitySafely( // 跳转失败时提示而不是静默无响应
                                            LogViewerActivity::class.java, // 目标类
                                            "无法打开日志页，请稍后重试" // 失败提示
                                        )
                                    },
                                    onOpenWhitelist = { // 打开白名单
                                        openActivitySafely( //
                                            AppListActivity::class.java, // 目标类
                                            "无法打开应用白名单页，请稍后重试" // 失败提示
                                        )
                                    },
                                    onOpenLaunchHistory = { // 打开应用打开记录
                                        openActivitySafely( //
                                            AppLaunchActivity::class.java, // 目标类
                                            "无法打开应用打开记录页，请稍后重试" // 失败提示
                                        )
                                    },
                                    notifGranted = notifGranted, // 通知访问权限状态（§10.3）
                                    onOpenNotifPermission = { // 跳系统"通知使用权"授权页（§10.3）
                                        startActivity( // 启动系统设置
                                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) // 通知监听授权列表 Action
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) // 新任务栈
                                        )
                                    },
                                    onOpenNotifications = { // 打开通知管理页（§10.3）
                                        openActivitySafely( //
                                            NotificationActivity::class.java, // 目标类
                                            "无法打开过滤详情页，请稍后重试" // 失败提示
                                        )
                                    },
                                    onOpenListenerHealth = { // 打开服务健康页（P0）
                                        openActivitySafely( //
                                            ListenerHealthActivity::class.java, // 目标类
                                            "无法打开服务健康页，请稍后重试" // 失败提示
                                        )
                                    },
                                    postNotifGranted = postNotifGranted, // 系统通知权限状态
                                    onOpenKeepAliveGuide = { // 打开保活体检页（2026-11-19）
                                        openActivitySafely(
                                            com.ltt.gkd.ui.guide.KeepAliveGuideActivity::class.java,
                                            "无法打开保活体检页，请稍后重试"
                                        )
                                    },
                                    onRequestPostNotif = { // 设置页点击"开启通知权限"
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) { // Android 13+
                                            postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) // 运行时权限请求
                                        } else { // 旧系统无运行时权限，只能跳应用通知设置
                                            startActivity(
                                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS) // 应用通知设置页
                                                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName) // 指定本应用
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) // 新任务栈
                                            )
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 导出本地规则到用户选择的文件。
     *
     * 将本地规则打包为 RuleSet 后序列化为 JSON，写入用户通过 SAF 选择的 URI。
     * 无本地规则时直接 Toast 提示。
     *
     * @param uri 用户通过 CreateDocument 选择的目标文件 URI。
     */
    private fun exportRules(uri: Uri) { // 导出规则到指定 URI
        launchSafe { // 安全启动协程
            val rules = repo.localRules.first() // 取本地规则首值（列表）
            if (rules.isEmpty()) { // 无本地规则
                toast("没有本地规则可导出"); return@launchSafe // 提示并中止
            }
            val rs = RuleSet(name = "小狐规则导出", rules = rules) // 打包为 RuleSet
            val json = globalAdapter<RuleSet>().toJson(rs) // 序列化为 JSON
            contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) } // 写入目标文件
            toast("已导出 ${rules.size} 条规则") // 提示成功
        }
    }

    /**
     * 从用户选择的 JSON 文件导入规则。
     *
     * 读取文件内容 → 反序列化为 RuleSet → 逐条保存到本地仓库 → reload。
     * 格式错误或读取失败时 Toast 提示并中止。
     *
     * @param uri 用户通过 OpenDocument 选择的源文件 URI。
     */
    private fun importRules(uri: Uri) { // 从指定 URI 导入规则
        launchSafe { // 安全启动协程
            val json = contentResolver.openInputStream(uri)?.use { // 打开输入流
                it.bufferedReader().readText() // 读取全部文本
            } ?: return@launchSafe // 为空则中止
            importRulesFromJson(json) // 复用统一的 JSON 导入逻辑
        }
    }

    /**
     * 从粘贴的 JSON 代码导入规则（导入方式二：直接粘贴 RuleSet JSON 文本）。
     *
     * 与文件导入共用 [importRulesFromJson] 解析逻辑，格式即本应用导出/订阅所用的
     * `RuleSet` JSON，因此"文件"与"代码"两种来源天然兼容同一套序列化格式。
     *
     * @param json 用户粘贴的 RuleSet JSON 文本。
     */
    private fun importRulesFromText(json: String) { // 从粘贴文本导入规则
        launchSafe { importRulesFromJson(json) } // 安全启动协程并复用统一解析
    }

    /**
     * 解析 RuleSet JSON 并逐条保存到本地仓库（文件导入与粘贴导入共用）。
     *
     * 导入的规则统一置 `uploaded=false`：导入内容并非当前用户所分享，
     * 不应携带原作者的"已分享"标记，避免本地卡片误显示分享徽章与使用量联动。
     *
     * @param json RuleSet JSON 文本；解析失败时 Toast 提示并中止。
     */
    private suspend fun importRulesFromJson(json: String) { // 统一的 JSON 导入解析逻辑
        val rs = runCatching { globalAdapter<RuleSet>().fromJson(json) }.getOrNull() // 尝试反序列化为 RuleSet
        if (rs == null) { // 解析失败
            toast("格式错误，导入失败（需为 RuleSet JSON）"); return // 提示并中止
        }
        val imported = repo.saveLocalRules(rs.rules.map { it.copy(uploaded = false) }) // 批量保存，只合并一次（修复 N+1 全量 reload）
        toast("成功导入 $imported 条规则") // 提示结果
    }

    private fun toast(msg: String) { // Toast 辅助函数
        // launchSafe 协程运行在 Dispatchers.Default，Toast 必须在主线程调用
        runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() } // 切换到主线程显示 Toast
    }

    /**
     * 打开应用内页面，并在失败时给出提示。
     *
     * Activity 未在清单注册、组件被系统禁用或 ROM 拦截时，[startActivity] 会抛异常；
     * 统一兜底避免用户看到"点了没反应"，也避免异常直接结束进程。
     */
    private fun openActivitySafely(target: Class<*>, failMsg: String) {
        runCatching { startActivity(Intent(this, target)) } // 尝试跳转
            .onFailure { toast(failMsg) } // 失败给出可见反馈
    }

    /**
     * 跳转无障碍设置并提示确认弹窗（§5.63）。
     *
     * vivo/OriginOS 开启无障碍后会弹「允许 / 卸载 / 禁止」确认框；直接返回会被判定为拒绝，
     * 系统自动把开关关掉——这正是"开启后回到小狐仍显示未开启"的真机复现路径。
     */
    private fun openA11ySettingsWithHint() {
        a11ySettingsLaunchedAt = SystemClock.elapsedRealtime() // 记录跳转时间，返回后进入"正在连接"过渡态
        toast("开启后请在系统弹窗点「允许」，否则开关会自动关闭")
        runCatching {
            startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { toast("无法打开无障碍设置，请到系统设置中手动开启") }
    }

    private fun hasPostNotificationPermission(): Boolean { // 检测系统通知是否可用
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager // 取通知管理器
        return nm?.areNotificationsEnabled() == true // 权限被拒或通道被关闭都会返回 false
    }

    /**
     * 检测无障碍服务是否已启用。
     *
     * 检查系统设置中的无障碍开关状态 + 服务实例是否运行。
     * 优先看系统设置：如果设置中已启用，即使服务因崩溃短暂未重启也视为"已开启"，
     * 避免用户误以为需要重新去设置里开关一次。
     */
    private fun isAccessibilityEnabled(): Boolean { // 检测无障碍服务启用状态
        // 1. 检查服务实例是否正在运行
        if (SkipAccessibilityService.instance != null) return true // 服务实例存在，直接返回 true
        // 2. 通过系统设置字符串检测（兼容 OPPO 等 ROM）
        val enabled = android.provider.Settings.Secure.getString( // 读取安全设置
            contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES // 已启用无障碍服务键
        ) ?: "" // 为空时用空串
        // 检查字符串中是否包含本应用的无障碍服务组件名
        if (enabled.contains("$packageName/")) return true // 包含包名即视为启用
        // 3. 兜底：通过 AccessibilityManager 检测
        val am = getSystemService(ACCESSIBILITY_SERVICE) as? AccessibilityManager // 取无障碍管理器
        val enabledServices = am?.getEnabledAccessibilityServiceList( // 获取已启用的无障碍服务列表
            android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK // 所有反馈类型
        ) ?: emptyList() // 为空时返回空列表
        return enabledServices.any { info -> // 只要有一个匹配本应用包名即视为启用
            info.resolveInfo.serviceInfo.packageName == packageName // 匹配包名
        }
    }
}

// ---- 自定义底部导航（胶囊形选中指示器） ----

/**
 * 底部导航项数据类。
 *
 * @param icon 图标矢量。
 * @param label 标签文字。
 */
private data class BottomNavItem( // 底部导航项
    val icon: androidx.compose.ui.graphics.vector.ImageVector, // 图标
    val label: String // 标签
)

/**
 * 自定义底部导航栏：胶囊形选中指示器。
 *
 * 选中项使用 primaryContainer 色胶囊背景包裹图标+文字，
 * 未选中项为灰色 outline 色，整体风格更柔和现代。
 *
 * @param selectedTab 当前选中 Tab 索引。
 * @param onTabSelected Tab 选中回调，参数为索引。
 * @param items 导航项列表。
 */
@androidx.compose.runtime.Composable // 标记为 Composable
private fun PillBottomNavigation( // 胶囊形底部导航
    selectedTab: Int, // 选中 Tab 索引
    onTabSelected: (Int) -> Unit, // 选中回调
    items: List<BottomNavItem> // 导航项列表
) {
    val scheme = MaterialTheme.colorScheme // 取当前颜色方案
    Surface( // 导航栏容器
        color = scheme.surface, // 背景色
        shadowElevation = 4.dp // 顶部阴影
    ) {
        Row( // 横向布局
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), // 项间距
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { index, item -> // 遍历每个导航项
                val selected = selectedTab == index // 是否选中
                Box( // 单项容器
                    modifier = Modifier
                        .weight(1f) // 平均分配宽度（高度由内容自然撑开，禁止 fillMaxHeight——Scaffold bottomBar 槽位最大高度约束为整屏，会把导航栏撑满全屏）
                        .then( // 条件修饰符
                            if (selected) Modifier.background( // 选中时胶囊背景
                                color = scheme.primaryContainer, // 主容器色
                                shape = RoundedCornerShape(24.dp) // 大圆角胶囊形
                            ) else Modifier // 未选中无背景
                        )
                        .clickable { onTabSelected(index) } // 点击切换
                        .padding(vertical = 8.dp), // 垂直内边距
                    contentAlignment = Alignment.Center // 内容居中
                ) {
                    Column( // 纵向排列图标+文字
                        horizontalAlignment = Alignment.CenterHorizontally, // 水平居中
                        verticalArrangement = Arrangement.spacedBy(2.dp) // 垂直间距
                    ) {
                        Icon( // 图标
                            item.icon, contentDescription = item.label, // 图标与描述
                            tint = if (selected) scheme.primary else scheme.outline, // 选中主色，未选中灰色
                            modifier = Modifier.size(24.dp) // 图标尺寸
                        )
                        Text( // 标签文字
                            item.label,
                            fontSize = 10.sp, // 字号（§5.48：缩小与 24dp 图标视觉协调）
                            color = if (selected) scheme.primary else scheme.outline, // 选中主色，未选中灰色
                            fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.SemiBold // 选中半粗
                            else androidx.compose.ui.text.font.FontWeight.Normal // 未选中常规
                        )
                    }
                }
            }
        }
    }
}
