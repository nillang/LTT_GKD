package com.ltt.gkd.service

import android.content.pm.PackageManager
import com.ltt.gkd.util.Logger
import rikka.shizuku.Shizuku

/**
 * Shizuku 授权与状态入口（§5.64，对齐 GKD 的 Shizuku 用法）。
 *
 * GKD 的用法可归纳为四步，本项目一一对应：
 * 1. 清单声明 `rikka.shizuku.ShizukuProvider`（AndroidManifest.xml）；
 * 2. 用户触发时调用 `Shizuku.requestPermission(code)` 弹授权框；
 * 3. 授权后通过 Shizuku UserService 以 shell 身份执行 `pm grant`，转 App 内直写；
 * 4. 查询 binder/权限状态驱动界面显示。
 *
 * 命令执行统一走 [A11yFixer.runShellCommand]，本对象只负责权限与状态，
 * 避免 UI 直接散落 Shizuku API 调用。
 */
object ShizukuController {

    /** 授权请求码：同一进程内唯一即可。 */
    const val REQUEST_CODE = 3201

    /** Shizuku 服务是否在运行（binder 可用）。 */
    fun isBinderAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** 是否已获得 Shizuku 授权（可执行 shell 命令）。 */
    fun hasPermission(): Boolean = runCatching {
        isBinderAlive() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /**
     * 请求 Shizuku 授权（由用户点击触发，不能静默弹窗）。
     *
     * @return false 表示 Shizuku 未安装/未运行，调用方应提示用户先启动 Shizuku
     */
    fun requestPermission(): Boolean = runCatching {
        if (!isBinderAlive()) return false // 未运行时不弹空授权
        Shizuku.requestPermission(REQUEST_CODE) // 拉起 Shizuku 授权框
        true
    }.onFailure { Logger.d("Shizuku 授权请求失败", it) }
        .getOrDefault(false)

    fun addPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
        runCatching { Shizuku.addRequestPermissionResultListener(listener) }
            .onFailure { Logger.d("注册 Shizuku 授权回调失败", it) }
    }

    fun removePermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
        runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
            .onFailure { Logger.d("注销 Shizuku 授权回调失败", it) }
    }
}
