package com.ltt.gkd.ui.main

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.ltt.gkd.ui.theme.LTTGKDTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 首页入口交互回归测试。
 *
 * 历史问题：文案写成「点击关闭」，但只有圆形电源按钮挂了点击手势，点文字毫无响应。
 * 现改为状态描述（服务运行中/服务未开启）+ 明确的「去系统设置开启/关闭」按钮，
 * 且文字区不再作为隐式入口。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HomeScreenClickTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `服务运行中点击去系统设置关闭触发一次切换`() {
        var toggles = 0 // 记录切换次数
        compose.setContent {
            LTTGKDTheme {
                HomeScreen(
                    serviceOn = true,
                    totalSkip = 0,
                    onToggleService = { toggles++ },
                    onViewHistory = {},
                    onResetTotal = {}
                )
            }
        }
        compose.onNodeWithText("去系统设置关闭").assertHasClickAction() // 必须是真按钮语义
        compose.onNodeWithText("去系统设置关闭").performClick()
        compose.waitForIdle()
        assertEquals("点击一次只应触发一次切换", 1, toggles)
    }

    @Test
    fun `服务未开启显示去系统设置开启并可点击`() {
        var toggles = 0
        compose.setContent {
            LTTGKDTheme {
                HomeScreen(
                    serviceOn = false,
                    totalSkip = 0,
                    onToggleService = { toggles++ },
                    onViewHistory = {},
                    onResetTotal = {}
                )
            }
        }
        compose.onNodeWithText("服务未开启").assertHasNoClickAction() // 状态文字不能长得像按钮
        compose.onNodeWithText("去系统设置开启").assertHasClickAction()
        compose.onNodeWithText("去系统设置开启").performClick()
        compose.waitForIdle()
        assertEquals(1, toggles)
    }
}
