package com.ltt.gkd.ui.health

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.ltt.gkd.ui.theme.LTTGKDTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 服务健康页视觉/交互区分回归测试。
 *
 * 真按钮必须带点击语义；「后台限制自检结果」只是结果列表的标题文字，
 * 不能呈现为按钮，也不能带点击动作（否则用户点了没反应）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ListenerHealthScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `真按钮可点击而结果标题不可点击`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.setContent {
            LTTGKDTheme {
                ListenerHealthScreen(
                    context = context,
                    onOpenSettings = {},
                    autoRefresh = false // 关闭 2 秒轮询，避免测试时钟被无限延迟拖住
                )
            }
        }

        compose.onNodeWithText("立即重绑").assertHasClickAction()
        compose.onNodeWithText("重新检测").assertHasClickAction()
        compose.onNodeWithText("打开通知使用权设置").assertHasClickAction()
        // 结果列表标题是纯文本，不能带按钮语义
        compose.onNodeWithText("后台限制自检结果").assertHasNoClickAction()
    }
}
