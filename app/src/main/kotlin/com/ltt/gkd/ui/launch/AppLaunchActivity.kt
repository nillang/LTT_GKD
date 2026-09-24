package com.ltt.gkd.ui.launch // 包声明：应用打开记录 UI 所在的包

import android.os.Bundle // 导入 Bundle
import androidx.activity.ComponentActivity // 导入 ComponentActivity
import androidx.activity.compose.setContent // 导入 setContent
import com.ltt.gkd.App // 导入 App，取全局 launchHistory 单例
import com.ltt.gkd.ui.theme.LTTGKDTheme // 导入应用主题

/**
 * 应用打开记录 Activity。
 *
 * 在 Compose 中挂载 [AppLaunchScreen]，展示每个应用被打开以及跳过结果。
 */
class AppLaunchActivity : ComponentActivity() { // 应用打开记录 Activity
    override fun onCreate(savedInstanceState: Bundle?) { // 创建回调
        super.onCreate(savedInstanceState) // 调用父类
        setContent { // 设置 Compose 内容
            LTTGKDTheme { // 应用主题包裹
                AppLaunchScreen( // 挂载打开记录页
                    launchHistory = App.get().launchHistory, // 打开记录存储
                    onBack = { finish() } // 返回即关闭当前 Activity
                )
            }
        }
    }
}