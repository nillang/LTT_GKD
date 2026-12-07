package com.ltt.gkd.service

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.ltt.gkd.util.ForegroundResolver
import com.ltt.gkd.util.Logger
import com.ltt.gkd.util.ProtectedScenes
import com.ltt.gkd.util.SecureSettingsList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 无障碍服务程序化自恢复工具（§10.6 P1-1，参照 GKD fixA11yService 实现）。
 *
 * 原理：`ENABLED_ACCESSIBILITY_SERVICES` / `ACCESSIBILITY_ENABLED` 存于 Settings.Secure 表，
 * 普通 App 无权写入；但 WRITE_SECURE_SETTINGS 属于 signature 级权限的例外——
 * **可通过 adb 授予任意应用**（一次授权重启后仍有效）：
 * `adb shell pm grant com.ltt.gkd android.permission.WRITE_SECURE_SETTINGS`
 *
 * 授权后小狐可在掉绑/重启后直接改写系统设置恢复无障碍服务，无需用户去设置页手动开启。
 *
 * 关键实现细节（GKD 源码验证）：列表**已含**本服务但绑定未恢复时（ColorOS 重启后的典型状态），
 * 直接写回相同值不会触发系统重启无障碍——必须**先移除 → 延时数百毫秒 → 再加回**，
 * 利用设置的两次变化强制系统重新走绑定流程。
 */
object A11yFixer { // 自恢复工具对象

    /** 教程展示用的 adb 授权命令（完整、可直接复制执行）。 */
    const val ADB_GRANT_COMMAND = "adb shell pm grant com.ltt.gkd android.permission.WRITE_SECURE_SETTINGS" // 授权命令常量

    /** 移除→加回之间的延时（毫秒）：太短系统不重启绑定，太长恢复慢，GKD 实测值域内取中。 */
    private const val REBIND_DELAY_MS = 500L // 重绑延时

    /**
     * 路径 A 的自适应退避序列（毫秒）。
     *
     * 旧实现是固定 5 分钟冷却，真机实证会把恢复拖成"6 分 25 秒不可用"：
     * 17:25:03 修好 → 17:25:04 系统又关掉 → 之后 5 分钟内一次都不重试。
     * 现改为：首次立即修，只有在"刚修好又被关"时才逐级退避（系统安全保护场景），
     * 一旦稳定超过 [STABLE_RESET_MS] 才重新需要修复，退避清零。
     */
    private val PATH_A_BACKOFF_MS = longArrayOf(0L, 10_000L, 20_000L, 45_000L, 90_000L, 180_000L)

    /**
     * 距上次路径 A 不足此值又需要修复 → 判定为"刚修好又被系统关闭"，升级退避。
     *
     * 2026-11-20 修正：原值 15 秒小于真机循环周期（诊断包实测 20~30 秒），
     * 导致两天 84 次断开里"退避中"一次都没命中——循环识别器整体失效。
     * 提到 60 秒后，20~30 秒的循环会逐级升档（10s→20s→45s→90s→180s）。
     */
    private const val RAPID_FLIP_WINDOW_MS = 60_000L

    /** 距上次路径 A 超过此值才再次需要修复 → 说明上次修复稳定生效过，退避清零。 */
    private const val STABLE_RESET_MS = 300_000L

    /** 路径 A 冷却时间的持久化（进程被杀后仍需生效）。 */
    private const val FIX_PREFS = "a11y_fixer_state" // 文件名
    /**
     * 上次修复尝试时间键。
     *
     * 字符串沿用旧值 "last_path_a_at"，避免升级后丢失退避档位；语义已扩展为"任一路径"。
     */
    private const val KEY_LAST_FIX_AT = "last_path_a_at" // 上次修复时间键
    private const val KEY_PATH_A_RAPID = "path_a_rapid" // 连续快速翻转次数（退避档位）

    /** 方案 A：敏感场景内连续跳过写入的次数（安全阀计数，持久化）。 */
    private const val KEY_PROTECTED_SKIPS = "protected_skips"

    /**
     * 敏感场景最多连续跳过的次数。
     *
     * 每次路径 A 触发都是一次"服务确实不在了"的证据；若前台判定始终认为是敏感界面，
     * 最多跳过 [MAX_PROTECTED_SKIPS] 次后强制写入，避免判定长期错误（如无使用情况访问权限
     * 且事件已过期）导致永不恢复。
     */
    private const val MAX_PROTECTED_SKIPS = 2

    /** Shizuku UserService 绑定超时（毫秒）：服务端异常时回调不来，超时后按失败处理。 */
    private const val USER_SERVICE_TIMEOUT_MS = 10_000L

    /**
     * 检查 WRITE_SECURE_SETTINGS 是否已授权。
     *
     * @return true 表示已授权，可执行 [fixA11yService]
     */
    fun hasSecureSettingsPermission(context: Context): Boolean = // 权限检查
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == // 检查签名级权限
                PackageManager.PERMISSION_GRANTED // 已授予

    /**
     * 检查 Shizuku 特权模式是否可用（§10.6 P2-3）。
     *
     * Shizuku 以 adb/shell 身份运行（用户在手机端用无线调试自助开启，免 PC 常驻），
     * 可执行 pm grant 等特权命令——是 WRITE_SECURE_SETTINGS（PC adb 授权）之外的备用路径。
     *
     * @return true 表示 Shizuku 已运行且已授权本应用
     */
    fun isShizukuAvailable(): Boolean = ShizukuController.hasPermission() // 统一由 ShizukuController 判定

    /** 已绑定的 Shizuku 壳服务实例（缓存，掉线时置空）。 */
    @Volatile private var shellService: IShellService? = null // 壳服务缓存引用

    /** 绑定参数与连接回调：解绑时必须成对回传，故随绑定一起保存。 */
    @Volatile private var shellArgs: rikka.shizuku.Shizuku.UserServiceArgs? = null // 绑定参数
    @Volatile private var shellConn: android.content.ServiceConnection? = null // 连接回调

    /** 绑定互斥：启动期自授权与无障碍自愈可能并发触发，避免重复拉起两个特权进程。 */
    private val bindMutex = Mutex() // 进程内串行化

    /**
     * 命令通道互斥（审查 P0-#12）。
     *
     * 壳服务实现是"exec 后 200ms 自杀"，而调用侧是"bind → exec → unbind"三段。
     * 两条命令并发时，第二条可能绑到正在自杀的同一进程（半路被 kill），
     * 或拿到一个已被另一条 unbind 掉的缓存实例。命令本身低频，直接串行化整段最稳。
     */
    private val shellExecMutex = Mutex() // 命令通道串行化

    /**
     * 修复互斥：onUnbind 立即修复、看门狗、保活轮询、一键恢复可能同时进入。
     *
     * 不加锁时两条调用各自 read-modify-write 启用列表，路径 B 的"移除→加回"
     * 还会与另一条交错，最终可能停在"已移除但没人加回"的状态（审查 P0-#14）。
     */
    private val fixMutex = Mutex() // 修复动作串行化

    /**
     * 是否正在执行"移除→延时→加回"（路径 B）。
     *
     * 路径 B 的第一次写入会立刻触发系统 onUnbind（诊断包实证：写入后 9ms 就记到"已断开"）。
     * onUnbind 的立即修复必须跳过这种自己制造的断开，否则会与 500ms 后的加回互相踩踏。
     */
    @Volatile private var rebindInProgress = false // 自家重绑进行中标记

    /** 是否正在执行移除→加回（供 onUnbind 判断本次断开是否由自己造成）。 */
    fun isRebindInProgress(): Boolean = rebindInProgress

    /** 最近一次修复是否因"学会场景"被门控跳过（2026-12-07，供 [A11yRecovery] 安排快速重试）。 */
    @Volatile private var learnedSceneSkipped = false

    /** 读取并清除 [learnedSceneSkipped]。 */
    fun consumeLearnedSceneSkip(): Boolean = learnedSceneSkipped.also { learnedSceneSkipped = false }

    /**
     * 自适应退避闸门：允许修复时占位并返回当前档位，处于退避窗口内返回 -1。
     *
     * 两条路径共用（审查意见：路径 B 原先完全没有退避，S0 上线后会每 8 秒做一次
     * "移除→加回"双写，是自己制造的抖动）。档位语义：首次 0（立即修）；
     * "60 秒内又需要修"逐级升到 5（3 分钟）；距上次超过 5 分钟视为稳定生效，档位清零。
     *
     * @param path "A"/"B"，仅用于日志
     * @return >=0 为本次使用的档位；-1 表示仍在退避窗口内
     */
    private fun consumeFixSlot(
        prefs: android.content.SharedPreferences,
        now: Long,
        path: String
    ): Int {
        val last = prefs.getLong(KEY_LAST_FIX_AT, 0L) // 上次修复时间（任一路径）
        val gap = if (last > 0L) now - last else Long.MAX_VALUE // 距上次尝试
        var rapid = prefs.getInt(KEY_PATH_A_RAPID, 0) // 当前档位
        if (gap >= STABLE_RESET_MS) { // 上次修复稳定生效过 → 清零
            rapid = 0
        } else if (gap < RAPID_FLIP_WINDOW_MS) { // 刚修好又被关 → 升档
            rapid = (rapid + 1).coerceAtMost(PATH_A_BACKOFF_MS.lastIndex)
        }
        val backoff = PATH_A_BACKOFF_MS[rapid] // 本档位等待时长
        if (gap < backoff) { // 未到下次允许时间
            Logger.d("fixA11y 退避中（路径$path ${gap / 1000}s/${backoff / 1000}s 档位=$rapid），跳过写设置")
            return -1 // 拒绝
        }
        prefs.edit()
            .putLong(KEY_LAST_FIX_AT, now) // 记录本次尝试
            .putInt(KEY_PATH_A_RAPID, rapid) // 持久化档位
            .apply()
        return rapid // 放行
    }

    /** 清零退避档位与敏感场景跳过计数（换前台场景时调用，2026-12-04）。 */
    fun resetBackoff(context: Context) {
        context.getSharedPreferences(FIX_PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_FIX_AT, 0L)
            .putInt(KEY_PATH_A_RAPID, 0)
            .putInt(KEY_PROTECTED_SKIPS, 0)
            .apply()
    }

    /**
     * 通过 Shizuku 以 shell 身份执行一条命令（§5.64）。
     *
     * 供"明文命令即可修复"的场景复用（如通知监听 `cmd notification allow_listener`），
     * 避免每个调用方各写一遍 Shizuku 绑定逻辑。
     *
     * 命令执行完立即解绑并停止特权进程：UserService 的 `daemon(false)` 在 vivo 上
     * 不会随客户端进程死亡自动回收（实测每次 App 启动都多留一个 :shell 进程），
     * 因此改为"用完即断"。命令本身是低频的（授权一次、监听重绑偶发），代价可接受。
     *
     * @return 退出码；-1 表示 Shizuku 不可用或执行失败
     */
    suspend fun runShellCommand(context: Context, command: String): Int = shellExecMutex.withLock { // 整段 bind→exec→unbind 串行
        if (!isShizukuAvailable()) return@withLock -1 // 未安装/未运行/未授权
        val shell = ensureShellService(context) ?: return@withLock -1 // 绑定壳服务
        val code = try {
            runCatching { shell.exec(command) } // shell 身份执行
                .onFailure { Logger.w("Shizuku 命令执行失败：$command", it) }
                .getOrDefault(-1)
        } finally {
            releaseShellService() // 用完即断，不留常驻特权进程
        }
        Logger.i("event=shizuku_exec code=$code cmd=$command") // 命令结果留痕，便于排查自愈失败
        code // 返回退出码
    }

    /** 解绑并停止 Shizuku 特权进程（失败仅记录，不影响命令结果）。 */
    private fun releaseShellService() {
        val args = shellArgs ?: return // 未绑定过
        val conn = shellConn ?: return // 未绑定过
        shellService = null // 清缓存
        shellArgs = null
        shellConn = null
        runCatching { rikka.shizuku.Shizuku.unbindUserService(args, conn, true) } // remove=true 停止进程
            .onFailure { Logger.d("Shizuku UserService 解绑失败（特权进程可能残留）", it) }
    }

    /**
     * 通过 Shizuku 授予 WRITE_SECURE_SETTINGS（§10.6 P2-3，参照 GKD PrivilegeContext.grantSelf）。
     *
     * 与"每次掉绑都跑 shell settings put"不同，本方案只通过 Shizuku 执行**一次**
     * `pm grant`——授权永久有效（重启保留），此后所有恢复走 App 内直写路径
     * （更快、不依赖 Shizuku 是否在运行）。
     *
     * 供 Shizuku 授权成功的回调立即调用，也可在 fixA11yService 内作为兜底。
     *
     * @return true 表示授权成功（此后 [hasSecureSettingsPermission] 为 true）
     */
    suspend fun grantSelf(context: Context): Boolean { // Shizuku 一次性自授权
        if (hasSecureSettingsPermission(context)) return true // 已授权：幂等短路，避免重复 pm grant
        if (!isShizukuAvailable()) { // Shizuku 不可用前置拦截
            Logger.d("Shizuku 不可用（未安装/未运行/未授权），跳过 Shizuku 授权路径") // 记录 debug
            return false // 直接失败
        }
        // 一次性 pm grant：成功后永久有效，后续恢复走 App 内直写（更快、不依赖 Shizuku 常驻）
        val code = runShellCommand(
            context,
            "pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"
        )
        return code == 0 // 退出码 0 = 成功
    }

    /**
     * 绑定（或复用缓存的）Shizuku UserService 壳服务。
     *
     * bindUserService 是异步回调，用 [suspendCancellableCoroutine] 包装为挂起调用。
     */
    private suspend fun ensureShellService(context: Context): IShellService? { // 壳服务绑定
        shellService?.let { return it } // 已绑定直接复用
        return bindMutex.withLock { // 并发调用串行化：只允许一次真实绑定
            shellService?.let { return@withLock it } // 等锁期间可能已被别的协程绑好
            runCatching { // 绑定护栏
                // 超时保护：Shizuku 进程异常时 onServiceConnected 可能永不回调，避免协程永久挂起
                kotlinx.coroutines.withTimeoutOrNull(USER_SERVICE_TIMEOUT_MS) {
                    kotlinx.coroutines.suspendCancellableCoroutine<IShellService?> { cont -> // 挂起等待回调
                        val args = rikka.shizuku.Shizuku.UserServiceArgs( // UserService 参数
                            ComponentName(context, ShellServiceImpl::class.java) // 实现类组件
                        ).daemon(false) // 非守护模式（用完即断，不常驻 Shizuku 进程）
                            // Shizuku 13 要求必填：缺失会在 bindUserService 内抛
                            // NullPointerException: process name suffix must not be null（实测 13.6/13.7）
                            .processNameSuffix("shell") // 进程名后缀，用于在 Shizuku 侧区分 UserService
                        val conn = object : android.content.ServiceConnection {
                            override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) {
                                val svc = IShellService.Stub.asInterface(binder) // 转 AIDL 接口
                                shellService = svc // 缓存实例
                                if (cont.isActive) cont.resumeWith(Result.success(svc)) // 恢复协程
                            }

                            override fun onServiceDisconnected(name: ComponentName?) { // 绑定断开
                                shellService = null // 清空缓存（下次重绑）
                            }
                        }
                        shellArgs = args // 保存参数与回调，供 releaseShellService 成对解绑
                        shellConn = conn
                        rikka.shizuku.Shizuku.bindUserService(args, conn) // 发起绑定
                    }
                }.also {
                    if (it == null) { // 超时：清理半绑定状态，避免回调迟到后残留特权进程
                        Logger.w("Shizuku UserService 绑定超时（${USER_SERVICE_TIMEOUT_MS}ms），按失败处理")
                        releaseShellService()
                    }
                }
            }.onFailure { // 绑定失败
                Logger.w("Shizuku UserService 绑定失败", it) // 记录 warn
            }.getOrNull() // 失败返回 null
        } // withLock 结束
    }

    /**
     * 程序化恢复无障碍服务（GKD 同款双路径 + Shizuku 备用授权）。
     *
     * 路径 A（列表不含本服务，如 ColorOS 重启后移除）：直接追加组件名 + 打开总开关；
     * 路径 B（列表已含但服务未绑定，如绑定故障）：先移除 → 延时 → 加回，强制系统重绑。
     *
     * 授权优先级：WRITE_SECURE_SETTINGS 直写（最快）→ Shizuku 一次性 pm grant 后转直写。
     * 本方法为挂起函数，路径 B 含延时，应在协程中调用。
     *
     * @return true 表示写指令已执行（绑定恢复为异步，需等待数秒后复查）
     */
    suspend fun fixA11yService(context: Context): Boolean = fixMutex.withLock { // 串行化：并发修复会交错写同一份启用列表
        if (SkipAccessibilityService.instance != null) { // 已有实例（另一条通道刚修好）
            Logger.d("fixA11y 跳过：服务实例已连接") // 记录幂等短路
            return@withLock true // 无需重复写设置
        }
        fixA11yServiceLocked(context) // 实际修复
    }

    /** [fixA11yService] 的实际实现；调用方必须已持有 [fixMutex]。 */
    private suspend fun fixA11yServiceLocked(context: Context): Boolean { // 恢复入口（挂起）
        learnedSceneSkipped = false // 只反映本次尝试
        if (!hasSecureSettingsPermission(context)) { // 未授权直写权限
            // §10.6 P2-3：Shizuku 备用通道——一次性 pm grant 后转直写（grant 成功即永久有效）
            val granted = grantSelf(context) // 尝试授权
            if (!granted || !hasSecureSettingsPermission(context)) { // 授权失败或未生效
                Logger.d("自恢复未授权（WRITE_SECURE_SETTINGS 缺失且 Shizuku 通道不可用），跳过 fixA11y") // 记录 debug
                return false // 直接失败
            }
            Logger.i("已通过 Shizuku 授予 WRITE_SECURE_SETTINGS，转 App 内直写路径") // 记录通道切换
        }
        return runCatching { // 写设置护栏：任何异常都按失败处理，不影响调用方
            val target = ComponentName(context, SkipAccessibilityService::class.java) // 本服务组件
                .flattenToString() // 展平为 "包名/类名"（系统存储格式）
            val key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES // 安全表无障碍服务键
            val enabled = SecureSettingsList.read(context, key) // 当前启用列表
            if (target in enabled) { // 路径 B：已含但绑定故障
                val prefs = context.getSharedPreferences(FIX_PREFS, Context.MODE_PRIVATE) // 退避状态
                if (consumeFixSlot(prefs, System.currentTimeMillis(), "B") < 0) return false // 退避窗口内不写
                Logger.i("fixA11y 路径B：列表已含本服务，执行移除→延时→加回强制重绑") // 记录路径
                rebindInProgress = true // 第一次写入会触发 onUnbind，标记为自家动作
                try { // 保证标记一定复位
                    SecureSettingsList.removeThenAdd(context, key, target, REBIND_DELAY_MS) // 强制重绑
                } finally {
                    rebindInProgress = false // 复位
                }
            } else { // 路径 A：列表不含（被移除）
                val prefs = context.getSharedPreferences(FIX_PREFS, Context.MODE_PRIVATE) // 退避与门控状态持久化
                // 方案 A（2026-11-19）：敏感场景内跳过写入。
                // vivo 在银行/支付/密码/扫码/系统设置页会移除无障碍，并在 225~668ms 内撤销我们的
                // 写回；在用户离开该界面前反复写入只会换来更多撤销。因此判定前台仍属敏感场景时
                // 直接放弃本次写入（等下一次轮询，届时若已离开就正常恢复）。
                // 安全阀：连续跳过 MAX_PROTECTED_SKIPS 次后强制写入，防止前台判定长期错误。
                val scene = ForegroundResolver.lastForeground(context) // 当前前台（可能为 null）
                val learnedOnly = ProtectedScenes.isLearnedOnly(scene) // 仅靠自动学习命中（可能误判）
                if (ProtectedScenes.isProtected(scene)) { // 命中敏感清单
                    val skips = prefs.getInt(KEY_PROTECTED_SKIPS, 0) // 已连续跳过次数
                    if (skips < MAX_PROTECTED_SKIPS) { // 未到安全阀
                        prefs.edit().putInt(KEY_PROTECTED_SKIPS, skips + 1).apply() // 计数 +1
                        Logger.i(
                            "event=fixa11y_gate skip reason=protected_scene " +
                                "pkg=$scene count=${skips + 1}/$MAX_PROTECTED_SKIPS" +
                                if (learnedOnly) " learned=true" else ""
                        )
                        // 学会场景不等 30 秒的轮询，由恢复协调者短延时重试（2026-12-07）
                        if (learnedOnly) learnedSceneSkipped = true
                        return false // 跳过本次写入（离开敏感场景后的轮询会正常修复）
                    }
                    Logger.i("event=fixa11y_gate bypass reason=safety_valve pkg=$scene") // 安全阀放行
                }
                prefs.edit().putInt(KEY_PROTECTED_SKIPS, 0).apply() // 非敏感场景 / 安全阀放行 → 计数清零
                // 自适应退避（2026-11-19；2026-11-20 抽出 consumeFixSlot 供两条路径共用）
                val rapid = consumeFixSlot(prefs, System.currentTimeMillis(), "A") // 退避闸门 + 占位
                if (rapid < 0) return false // 退避窗口内不写设置
                Logger.i(
                    "fixA11y 路径A：列表不含本服务，直接追加并打开总开关" +
                        if (rapid > 0) "（连续快速关闭，档位 $rapid）" else ""
                )
                SecureSettingsList.removeThenAdd(context, key, target, REBIND_DELAY_MS) // 追加本服务
                // 学会场景内的写回：记录结果，多数撑过去即降级（2026-12-07）
                if (learnedOnly && scene != null) LearnedScenes.onWriteBack(context, scene)
            }
            Settings.Secure.putInt( // 无论哪条路径，确保总开关打开
                context.contentResolver, // 解析器
                Settings.Secure.ACCESSIBILITY_ENABLED, // 总开关键
                1 // 开启
            ) // 总开关置开
            true // 指令执行成功
        }.onFailure { // 写入失败
            Logger.w("fixA11y 写设置失败", it) // 记录 warn
        }.getOrDefault(false) // 异常按失败返回
    }
}
