package com.ltt.gkd.data.rule

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * RuleSnapshot 单一事实源与异步查找单测（R-M2 / R-m6）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RuleSnapshotTest {

    private lateinit var context: Context
    private lateinit var repo: RuleRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.filesDir.mkdirs()
        File(context.filesDir, RuleRepository.LOCAL_DIR_PATH).mkdirs()
        File(context.filesDir, RuleRepository.SUBSCRIBED_DIR_PATH).mkdirs()
        repo = RuleRepository(context)
        File(context.filesDir, RuleRepository.LOCAL_DIR_PATH).listFiles()?.forEach { it.delete() }
        File(context.filesDir, RuleRepository.SUBSCRIBED_DIR_PATH).listFiles()?.forEach { it.delete() }
    }

    private fun localRule(id: String) = Rule(
        id = id,
        name = id,
        packageName = "com.example.snapshot",
        source = RuleSource.LOCAL,
        createdAt = System.currentTimeMillis()
    )

    @Test
    fun `派生流全部来自同一快照`() = runBlocking {
        repo.reload()
        val snapshot = repo.snapshot.value
        assertEquals(snapshot.rules, repo.rules.value)
        assertEquals(snapshot.builtInGroups, repo.builtInGroups.value)
        assertEquals(snapshot.localRules, repo.localRules.value)
        assertEquals(snapshot.subscribedInactive, repo.subscribedInactive.value)
        assertEquals(snapshot.overrides, repo.overrides.value)
        assertEquals(snapshot.subscribedRules, repo.subscribedRules.value)
        assertEquals(snapshot.builtInRules, repo.builtInRules.value)
    }

    @Test
    fun `保存本地规则后合并规则与本地列表同时可见`() = runBlocking {
        repo.reload()
        val ok = repo.saveLocalRule(localRule("snapshot_atomic_1"))
        assertTrue(ok)
        assertTrue(repo.rules.value.any { it.id == "snapshot_atomic_1" })
        assertTrue(repo.localRules.value.any { it.id == "snapshot_atomic_1" })
        assertEquals(repo.rules.value, repo.snapshot.value.rules)
    }

    @Test
    fun `批量保存只合并一次`() = runBlocking {
        repo.reload()
        val before = repo.reloadExecutionCount
        val saved = repo.saveLocalRules(listOf(localRule("snapshot_batch_1"), localRule("snapshot_batch_2")))
        assertEquals(2, saved)
        assertEquals(before + 1, repo.reloadExecutionCount)
    }

    @Test
    fun `并发刷新被合并而非逐个执行`() = runBlocking {
        repo.reload()
        val before = repo.reloadExecutionCount
        coroutineScope {
            repeat(8) { launch(Dispatchers.IO) { repo.reload() } }
        }
        val executed = repo.reloadExecutionCount - before
        assertTrue("并发刷新应被合并，实际执行 $executed 次", executed < 8)
    }

    @Test
    fun `异步按 ID 查找本地规则`() = runBlocking {
        repo.saveLocalRule(localRule("snapshot_find_1"))
        val found = repo.findRuleById("snapshot_find_1")
        assertEquals("snapshot_find_1", found?.id)
    }

    @Test
    fun `异步按 ID 查找不存在的规则返回空`() = runBlocking {
        assertNull(repo.findRuleById("not_exist_rule"))
        assertNull(repo.findRuleById(""))
    }

    @Test
    fun `不支持的规则集版本被拒绝加载`() = runBlocking {
        // n2：未知版本不按当前语义解析
        File(context.filesDir, RuleRepository.LOCAL_DIR_PATH).let { dir ->
            File(dir, "manual_unsupported.json").writeText(
                """{"name":"未来版本","version":2,"rules":[{"id":"future_rule","name":"未来","packageName":"com.example.snapshot","match":{"type":"TEXT","text":["跳过"]},"action":{"type":"CLICK_NODE"}}]}"""
            )
        }
        repo.reload()
        assertFalse(repo.rules.value.any { it.id == "future_rule" })
        assertFalse(repo.localRules.value.any { it.id == "future_rule" })
    }

    @Test
    fun `支持的规则集版本正常加载`() = runBlocking {
        File(context.filesDir, RuleRepository.LOCAL_DIR_PATH).let { dir ->
            File(dir, "manual_supported.json").writeText(
                """{"name":"当前版本","version":1,"rules":[{"id":"supported_rule","name":"当前","packageName":"com.example.snapshot","match":{"type":"TEXT","text":["跳过"]},"action":{"type":"CLICK_NODE"}}]}"""
            )
        }
        repo.reload()
        assertTrue(repo.localRules.value.any { it.id == "supported_rule" })
    }

    @Test
    fun `删除不存在的本地规则不触发合并`() = runBlocking {
        repo.reload()
        val before = repo.reloadExecutionCount
        assertFalse(repo.deleteLocalRule("not_exist_rule"))
        assertEquals(before, repo.reloadExecutionCount)
    }
}
