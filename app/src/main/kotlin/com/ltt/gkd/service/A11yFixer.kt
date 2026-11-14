package com.ltt.gkd.service

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.ltt.gkd.util.Logger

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
    fun isShizukuAvailable(): Boolean = runCatching { // 可用性检查护栏
        rikka.shizuku.Shizuku.pingBinder() && // Shizuku 服务在运行
                rikka.shizuku.Shizuku.checkSelfPermission() == // 检查本应用权限
                android.content.pm.PackageManager.PERMISSION_GRANTED // 已授权（标准权限码）
    }.getOrDefault(false) // 任何异常（未安装/未运行）按不可用处理

    /** 已绑定的 Shizuku 壳服务实例（缓存，掉线时置空）。 */
    @Volatile private var shellService: IShellService? = null // 壳服务缓存引用

    /**
     * 通过 Shizuku 授予 WRITE_SECURE_SETTINGS（§10.6 P2-3，参照 GKD PrivilegeContext.grantSelf）。
     *
     * 与"每次掉绑都跑 shell settings put"不同，本方案只通过 Shizuku 执行**一次**
     * `pm grant`——授权永久有效（重启保留），此后所有恢复走 App 内直写路径
     * （更快、不依赖 Shizuku 是否在运行）。
     *
     * @return true 表示授权成功（此后 [hasSecureSettingsPermission] 为 true）
     */
    private suspend fun grantSecureSettingsViaShizuku(context: Context): Boolean { // Shizuku 授权路径
        if (!isShizukuAvailable()) { // Shizuku 不可用前置拦截
            Logger.d("Shizuku 不可用（未安装/未运行/未授权），跳过 Shizuku 授权路径") // 记录 debug
            return false // 直接失败
        }
        val shell = ensureShellService(context) ?: return false // 绑定壳服务（失败即返回）
        val code = runCatching { // 执行护栏
            shell.exec("pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS") // shell 身份授权
        }.onFailure { // 执行失败
            Logger.w("Shizuku pm grant 执行失败", it) // 记录 warn
        }.getOrDefault(-1) // 异常按失败码
        return code == 0 // 退出码 0 = 成功
    }

    /**
     * 绑定（或复用缓存的）Shizuku UserService 壳服务。
     *
     * bindUserService 是异步回调，用 [suspendCancellableCoroutine] 包装为挂起调用。
     */
    private suspend fun ensureShellService(context: Context): IShellService? { // 壳服务绑定
        shellService?.let { return it } // 已绑定直接复用
        return runCatching { // 绑定护栏
            kotlinx.coroutines.suspendCancellableCoroutine<IShellService?> { cont -> // 挂起等待回调
                val args = rikka.shizuku.Shizuku.UserServiceArgs( // UserService 参数
                    ComponentName(context, ShellServiceImpl::class.java) // 实现类组件
                ).daemon(false) // 非守护模式（用完即断，不常驻 Shizuku 进程）
                rikka.shizuku.Shizuku.bindUserService(args, object : android.content.ServiceConnection { // 绑定
                    override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) { // 绑定成功
                        val svc = IShellService.Stub.asInterface(binder) // 转 AIDL 接口
                        shellService = svc // 缓存实例
                        if (cont.isActive) cont.resumeWith(Result.success(svc)) // 恢复协程
                    }
                    override fun onServiceDisconnected(name: ComponentName?) { // 绑定断开
                        shellService = null // 清空缓存（下次重绑）
                    }
                })
            }
        }.onFailure { // 绑定失败
            Logger.w("Shizuku UserService 绑定失败", it) // 记录 warn
        }.getOrNull() // 失败返回 null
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
    suspend fun fixA11yService(context: Context): Boolean { // 恢复入口（挂起）
        if (!hasSecureSettingsPermission(context)) { // 未授权直写权限
            // §10.6 P2-3：Shizuku 备用通道——一次性 pm grant 后转直写（grant 成功即永久有效）
            val granted = grantSecureSettingsViaShizuku(context) // 尝试授权
            if (!granted || !hasSecureSettingsPermission(context)) { // 授权失败或未生效
                Logger.d("自恢复未授权（WRITE_SECURE_SETTINGS 缺失且 Shizuku 通道不可用），跳过 fixA11y") // 记录 debug
                return false // 直接失败
            }
            Logger.i("已通过 Shizuku 授予 WRITE_SECURE_SETTINGS，转 App 内直写路径") // 记录通道切换
        }
        return runCatching { // 写设置护栏：任何异常都按失败处理，不影响调用方
            val target = ComponentName(context, SkipAccessibilityService::class.java) // 本服务组件
                .flattenToString() // 展平为 "包名/类名"（系统存储格式）
            val resolver = context.contentResolver // 内容解析器
            val current = Settings.Secure.getString( // 读取当前启用列表
                resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES // 安全表无障碍服务键
            ) ?: "" // 空列表兜底为空串
            val enabled = current.split(':') // 冒号分隔的多服务列表
                .filter { it.isNotBlank() } // 去空项
            if (target in enabled) { // 路径 B：已含但绑定故障
                Logger.i("fixA11y 路径B：列表已含本服务，执行移除→延时→加回强制重绑") // 记录路径
                val without = enabled.filter { it != target } // 移除本服务
                Settings.Secure.putString( // 第一步：移除
                    resolver, // 解析器
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, // 目标键
                    without.joinToString(":") // 重新拼接（可能为空串）
                ) // 移除完成
                kotlinx.coroutines.delay(REBIND_DELAY_MS) // 关键延时：等待系统消化移除事件
                Settings.Secure.putString( // 第二步：加回
                    resolver, // 解析器
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, // 目标键
                    (without + target).joinToString(":") // 移除项 + 本服务
                ) // 加回完成
            } else { // 路径 A：列表不含（被移除）
                Logger.i("fixA11y 路径A：列表不含本服务，直接追加并打开总开关") // 记录路径
                Settings.Secure.putString( // 追加本服务
                    resolver, // 解析器
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, // 目标键
                    (enabled + target).joinToString(":") // 现有项 + 本服务
                ) // 追加完成
            }
            Settings.Secure.putInt( // 无论哪条路径，确保总开关打开
                resolver, // 解析器
                Settings.Secure.ACCESSIBILITY_ENABLED, // 总开关键
                1 // 开启
            ) // 总开关置开
            true // 指令执行成功
        }.onFailure { // 写入失败
            Logger.w("fixA11y 写设置失败", it) // 记录 warn
        }.getOrDefault(false) // 异常按失败返回
    }
}
