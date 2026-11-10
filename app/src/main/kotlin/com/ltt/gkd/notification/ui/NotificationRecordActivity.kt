package com.ltt.gkd.notification.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.ltt.gkd.App
import com.ltt.gkd.ui.theme.LTTGKDTheme

/**
 * 拦截记录 Activity（§5.46 从通知管理页拆出的独立页）。
 *
 * 全屏子页模式（与 NotificationActivity 同构）：挂载 [NotificationRecordScreen]，
 * 展示累计拦截统计、7 天趋势图与最近通知（含一键静默反推规则）。
 */
class NotificationRecordActivity : ComponentActivity() { // 拦截记录 Activity
    override fun onCreate(savedInstanceState: Bundle?) { // 创建回调
        super.onCreate(savedInstanceState) // 调用父类
        setContent { // 设置 Compose 内容
            LTTGKDTheme { // 应用主题包裹
                NotificationRecordScreen( // 挂载拦截记录页
                    ruleStore = App.get().notificationRules, // 规则存储（静默按钮生成规则）
                    history = App.get().notificationStore, // 历史存储（App 单例）
                    onBack = { finish() } // 返回即关闭当前 Activity
                )
            }
        }
    }
}
