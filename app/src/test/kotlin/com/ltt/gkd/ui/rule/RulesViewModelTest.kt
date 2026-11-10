package com.ltt.gkd.ui.rule

import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.data.rule.RuleRepository
import com.ltt.gkd.data.subscription.SubscriptionSource
import com.ltt.gkd.data.subscription.SubscriptionStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * RulesViewModel 行为单测（R-M10）。
 */
class RulesViewModelTest {

    private fun repoMock(): RuleRepository {
        val repo = mockk<RuleRepository>(relaxed = true)
        every { repo.localRules } returns MutableStateFlow<List<Rule>>(emptyList())
        every { repo.subscribedRules } returns MutableStateFlow<List<Rule>>(emptyList())
        every { repo.subscribedInactive } returns MutableStateFlow<List<Rule>>(emptyList())
        every { repo.builtInRules } returns MutableStateFlow<List<Rule>>(emptyList())
        every { repo.builtInGroups } returns MutableStateFlow(emptyList())
        every { repo.overrides } returns MutableStateFlow(emptyMap())
        return repo
    }

    private fun settingsMock(): SettingsStore {
        val settings = mockk<SettingsStore>(relaxed = true)
        every { settings.disabledRuleIds } returns flowOf(emptySet())
        return settings
    }

    private fun subscriptionsMock(): SubscriptionStore {
        val store = mockk<SubscriptionStore>(relaxed = true)
        every { store.sources } returns flowOf(listOf<SubscriptionSource>())
        return store
    }

    @Test
    fun `刷新委托给仓库`() = runTest {
        val repo = repoMock()
        coEvery { repo.reload() } returns Unit
        RulesViewModel(repo, settingsMock(), subscriptionsMock(), this).reload()
        advanceUntilIdle()
        coVerify(exactly = 1) { repo.reload() }
    }

    @Test
    fun `单条规则开关写入设置`() = runTest {
        val settings = settingsMock()
        RulesViewModel(repoMock(), settings, subscriptionsMock(), this).setRuleEnabled("r1", false)
        advanceUntilIdle()
        coVerify { settings.setRuleEnabled("r1", false) }
    }

    @Test
    fun `合集批量开关写入设置`() = runTest {
        val settings = settingsMock()
        RulesViewModel(repoMock(), settings, subscriptionsMock(), this)
            .setRulesEnabled(listOf("a", "b"), true)
        advanceUntilIdle()
        coVerify { settings.setRulesEnabled(listOf("a", "b"), true) }
    }

    @Test
    fun `订阅源开关写入订阅存储`() = runTest {
        val sources = subscriptionsMock()
        RulesViewModel(repoMock(), settingsMock(), sources, this).setSourceEnabled("s1", true)
        advanceUntilIdle()
        coVerify { sources.setEnabled("s1", true) }
    }

    @Test
    fun `删除本地规则委托给仓库`() = runTest {
        val repo = repoMock()
        coEvery { repo.deleteLocalRule(any()) } returns true
        RulesViewModel(repo, settingsMock(), subscriptionsMock(), this).deleteLocalRule("local1")
        advanceUntilIdle()
        coVerify { repo.deleteLocalRule("local1") }
    }

    @Test
    fun `删除订阅源同时清理落地文件并重新合并`() = runTest {
        val repo = repoMock()
        val subscriptions = subscriptionsMock()
        val dir = kotlin.io.path.createTempDirectory("rules-vm").toFile()
        val target = File(dir, "s1__rules.json").apply { writeText("{}") }
        val keep = File(dir, "s2__rules.json").apply { writeText("{}") }
        every { repo.subscribedDirFile } returns dir
        coEvery { subscriptions.delete(any()) } returns Unit
        coEvery { repo.reload() } returns Unit

        RulesViewModel(repo, settingsMock(), subscriptions, this).deleteSource("s1")
        advanceUntilIdle()

        assertFalse("目标源文件应被删除", target.exists())
        assertTrue("其它源文件应保留", keep.exists())
        coVerify { subscriptions.delete("s1") }
        coVerify(exactly = 1) { repo.reload() }
        dir.deleteRecursively()
    }
}
