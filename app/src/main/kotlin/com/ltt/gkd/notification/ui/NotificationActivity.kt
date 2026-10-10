package com.ltt.gkd.notification.ui // 声明包名，通知管理 UI 所在的包

import android.os.Bundle // 导入 Bundle
import androidx.activity.ComponentActivity // 导入 ComponentActivity
import androidx.activity.compose.setContent // 导入 setContent
import com.ltt.gkd.App // 导入 App，取全局单例
import com.ltt.gkd.ui.theme.LTTGKDTheme // 导入应用主题

/**
 * 过滤详情 Activity（§5.46 由"通知管理"改名）。
 *
 * 全屏子页模式（与 AppLaunchActivity 同构）：在 Compose 中挂载 [NotificationScreen]，
 * 展示拦截模式选择与过滤规则编辑（统计/趋势/历史已移至 NotificationRecordActivity）。
 */
class NotificationActivity : ComponentActivity() { // 过滤详情 Activity
    override fun onCreate(savedInstanceState: Bundle?) { // 创建回调
        super.onCreate(savedInstanceState) // 调用父类
        setContent { // 设置 Compose 内容
            LTTGKDTheme { // 应用主题包裹
                NotificationScreen( // 挂载过滤详情页
                    ruleStore = App.get().notificationRules, // 规则存储（App 单例）
                    onBack = { finish() } // 返回即关闭当前 Activity
                )
            }
        }
    }
}
