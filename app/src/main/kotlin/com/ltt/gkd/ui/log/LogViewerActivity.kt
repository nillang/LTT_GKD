package com.ltt.gkd.ui.log

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.ltt.gkd.ui.log.LogViewerScreen
import com.ltt.gkd.ui.theme.LTTGKDTheme

/**
 * 日志查看 Activity。
 *
 * 在 Compose 中挂载 [LogViewerScreen]，用于展示运行期间输出的日志内容。
 */
class LogViewerActivity : ComponentActivity() { // 日志查看 Activity
    /**
     * 初始化界面并加载日志查看页。
     */
    override fun onCreate(savedInstanceState: Bundle?) { // 创建回调
        super.onCreate(savedInstanceState) // 调用父类
        setContent { LTTGKDTheme { LogViewerScreen() } } // 挂载 Compose
    }
}
