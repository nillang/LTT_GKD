package com.ltt.gkd.ui.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.ltt.gkd.App
import com.ltt.gkd.data.app.AppListRepository
import com.ltt.gkd.ui.app.AppListScreen
import com.ltt.gkd.ui.theme.LTTGKDTheme

/**
 * 应用列表（白名单管理）Activity。
 *
 * 负责初始化 [AppListRepository] 与全局 [com.ltt.gkd.data.app.WhitelistStore]，
 * 并在 Compose 中承载 [AppListScreen] 界面。
 */
class AppListActivity : ComponentActivity() { // 应用列表 Activity

    override fun onCreate(savedInstanceState: Bundle?) { // 创建回调
        super.onCreate(savedInstanceState) // 调用父类
        // 初始化应用列表数据仓库
        val repo = AppListRepository(this) // 创建仓库
        // 取全局单例白名单存储
        val whitelist = App.get().whitelist // 取全局白名单
        setContent { LTTGKDTheme { AppListScreen(repo = repo, whitelist = whitelist) } } // 挂载 Compose
    }
}
