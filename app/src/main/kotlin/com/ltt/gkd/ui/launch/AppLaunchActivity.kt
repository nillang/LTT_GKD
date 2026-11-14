package com.ltt.gkd.ui.launch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.ltt.gkd.App
import com.ltt.gkd.ui.theme.LTTGKDTheme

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
                    whitelist = App.get().whitelist, // 白名单存储（§5.63：快捷加入跳过）
                    onBack = { finish() } // 返回即关闭当前 Activity
                )
            }
        }
    }
}
