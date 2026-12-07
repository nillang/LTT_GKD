package com.ltt.gkd.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.ltt.gkd.App
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 快捷设置磁贴服务（§10.6 P2-1，参照 GKD TileService 无感保活设计）。
 *
 * 机制：用户每次下拉通知栏，系统回调 [onStartListening]（磁贴可见时）——
 * 这是**零成本的保活触发点**：不占后台资源，用户日常下拉通知栏即完成一次
 * 服务状态检查与自愈，GKD 实测此路径比周期看门狗更高频、更及时。
 *
 * 检查链（3 秒节流，防连续下拉重复触发）：
 * 1. 无障碍在连 → 磁贴置 ACTIVE（绿色），无操作；
 * 2. 掉绑且已授权 WRITE_SECURE_SETTINGS → 静默 fixA11y 自动恢复；
 * 3. 掉绑未授权 → 磁贴置 INACTIVE（灰色）提醒用户，点击磁贴跳设置页。
 *
 * 点击行为：服务正常时打开小狐主界面；掉绑时优先自动修复，失败跳无障碍设置页。
 */
class FoxTileService : TileService() { // 磁贴服务类

    companion object { // 伴生对象：常量集中
        /** 检查节流间隔（毫秒）：连续下拉通知栏不重复触发检查。 */
        private const val CHECK_THROTTLE_MS = 3_000L // 3 秒节流
        /** 上次检查时间戳（毫秒），跨磁贴回调节流。 */
        @Volatile private var lastCheckAt = 0L // 上次检查时间
    }

    /** 磁贴变为可见（用户下拉通知栏）时回调：执行状态检查与自愈。 */
    override fun onStartListening() { // 磁贴可见回调
        super.onStartListening() // 调用父类
        val now = System.currentTimeMillis() // 当前时间
        if (now - lastCheckAt < CHECK_THROTTLE_MS) { // 节流窗口内
            updateTileState() // 仅刷新磁贴外观（不重复执行重检查）
            return // 结束
        }
        lastCheckAt = now // 更新检查时间
        updateTileState() // 先按当前状态刷新磁贴
        // 掉绑自愈：特权通道可用（直写授权或 Shizuku）时静默修复（无障碍在连时无副作用直接跳过）
        if (SkipAccessibilityService.instance == null && // 无障碍掉绑
            (A11yFixer.hasSecureSettingsPermission(this) || A11yFixer.isShizukuAvailable())) { // 且通道可用
            Logger.i("磁贴触发：无障碍掉绑且已授权，执行 fixA11y 自愈") // 记录触发来源
            App.get().appScope.launch { // 全局作用域异步（磁贴回调须快速返回）
                runCatching { A11yFixer.fixA11yService(this@FoxTileService) } // 执行修复
                    .onFailure { Logger.w("磁贴触发 fixA11y 失败", it) } // 失败记日志
                delay(3_000L) // 等待系统异步重绑
                updateTileState() // 复查后刷新磁贴状态
            }
        }
    }

    /** 磁贴点击回调：正常时打开主界面；掉绑时修复或跳设置页。 */
    override fun onClick() { // 点击磁贴
        super.onClick() // 调用父类
        if (SkipAccessibilityService.instance != null) { // 服务正常
            runCatching { // 打开主界面
                packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
                    launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) // 新任务栈
                    launchFromTile(launch) // 按 API 选择重载启动
                }
            }.onFailure { Logger.d("磁贴点击打开主界面失败", it) } // 失败记 debug
        } else { // 服务掉绑
            if (A11yFixer.hasSecureSettingsPermission(this) || A11yFixer.isShizukuAvailable()) { // 通道可用：直接修复
                App.get().appScope.launch { // 异步修复
                    runCatching { A11yFixer.fixA11yService(this@FoxTileService) } // 执行
                        .onFailure { Logger.w("磁贴点击 fixA11y 失败", it) } // 失败记日志
                }
            } else { // 未授权：跳无障碍设置页
                runCatching { // 拉起设置页
                    val intent = android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS) // 直达设置
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) // 新任务栈
                    launchFromTile(intent) // 按 API 选择重载启动
                }.onFailure { Logger.d("磁贴点击跳设置页失败", it) } // 失败记 debug
            }
        }
    }

    /** 磁贴启动统一入口：API 34+ 用 PendingIntent 重载，低版本无该重载只能走旧 Intent 重载。 */
    @SuppressLint("StartActivityAndCollapseDeprecated") // 低版本分支的旧重载是唯一可用路径
    private fun launchFromTile(intent: Intent) {
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            startActivityAndCollapse(intent)
        }
    }

    /** 按无障碍连接状态刷新磁贴外观（在连=ACTIVE 绿色 / 掉绑=INACTIVE 灰色）。 */
    private fun updateTileState() { // 刷新磁贴状态
        runCatching { // 护栏：磁贴 API 异常不影响功能
            val tile = qsTile ?: return // 取磁贴对象，空则跳过
            if (SkipAccessibilityService.instance != null) { // 无障碍在连
                tile.state = Tile.STATE_ACTIVE // 绿色激活态
            } else { // 掉绑
                tile.state = Tile.STATE_INACTIVE // 灰色提醒态
            }
            tile.updateTile() // 提交更新
        }.onFailure { Logger.d("磁贴状态刷新失败", it) } // 失败记 debug
    }
}
