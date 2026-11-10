package com.ltt.gkd.ui.settings

import com.ltt.gkd.data.prefs.SettingsStore
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SettingsViewModel 行为单测（R-M10）。
 *
 * 只验证"输入校验 + 是否把正确参数交给 SettingsStore"，不触碰真实 DataStore。
 */
class SettingsViewModelTest {

    private fun vm(settings: SettingsStore, scope: kotlinx.coroutines.CoroutineScope) =
        SettingsViewModel(settings, scope)

    @Test
    fun `OCR 开关写入存储`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        vm(settings, this).setOcrEnabled(true)
        advanceUntilIdle()
        coVerify { settings.setOcr(true) }
    }

    @Test
    fun `订阅开关写入存储`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        vm(settings, this).setSubscriptionEnabled(false)
        advanceUntilIdle()
        coVerify { settings.setSubscription(false) }
    }

    @Test
    fun `跳过通知开关写入存储`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        vm(settings, this).setSkipNotificationEnabled(true)
        advanceUntilIdle()
        coVerify { settings.setSkipNotification(true) }
    }

    @Test
    fun `通知管理总开关写入存储`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        vm(settings, this).setNotificationManagerEnabled(true)
        advanceUntilIdle()
        coVerify { settings.setNotificationEnabled(true) }
    }

    @Test
    fun `详细日志开关写入存储`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        vm(settings, this).setLogEnabled(true)
        advanceUntilIdle()
        coVerify { settings.setLog(true) }
    }

    @Test
    fun `悬浮窗保活开关写入存储`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        vm(settings, this).setKeepAliveOverlayEnabled(true)
        advanceUntilIdle()
        coVerify { settings.setKeepAliveOverlay(true) }
    }

    @Test
    fun `订阅间隔边界值可保存`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        val model = vm(settings, this)
        assertTrue(model.saveSubscriptionInterval("1"))
        assertTrue(model.saveSubscriptionInterval("168"))
        advanceUntilIdle()
        coVerify { settings.setSubscriptionInterval(1) }
        coVerify { settings.setSubscriptionInterval(168) }
    }

    @Test
    fun `订阅间隔越界或非数字被拒绝`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        val model = vm(settings, this)
        assertFalse(model.saveSubscriptionInterval("0"))
        assertFalse(model.saveSubscriptionInterval("169"))
        assertFalse(model.saveSubscriptionInterval("abc"))
        assertFalse(model.saveSubscriptionInterval("  "))
        advanceUntilIdle()
        coVerify(exactly = 0) { settings.setSubscriptionInterval(any()) }
    }

    @Test
    fun `GitHub Token 保存前去除首尾空白`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        vm(settings, this).saveGithubToken("  token123  ")
        advanceUntilIdle()
        coVerify { settings.setGithubToken("token123") }
    }

    @Test
    fun `Gist ID 保存前去除首尾空白`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        vm(settings, this).saveGistId("  gist99  ")
        advanceUntilIdle()
        coVerify { settings.setGistId("gist99") }
    }

    @Test
    fun `订阅地址保存前去除首尾空白`() = runTest {
        val settings = mockk<SettingsStore>(relaxed = true)
        vm(settings, this).saveSubscriptionUrl("  https://example.com/rules.json  ")
        advanceUntilIdle()
        coVerify { settings.setSubscriptionUrl("https://example.com/rules.json") }
    }
}
