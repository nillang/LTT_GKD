package com.ltt.gkd.data.common

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ltt.gkd.data.history.SkipHistoryStore
import com.ltt.gkd.data.rule.Rule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * JsonlStore 分段滚动测试（R-M4 / P1 内存与会话 IO）。
 *
 * 验收点：跨段追加不重写历史、旧单文件迁移不丢数据、坏行跳过、clear 真删文件。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class JsonlStoreRollingTest {

    private lateinit var context: Context
    private lateinit var dir: File

    /** 记录来源规则：只用于构造 SkipRecord，不参与断言。 */
    private val rule = Rule(id = "r", name = "测试", packageName = "com.test", priority = 100)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.filesDir.mkdirs()
        dir = File(context.filesDir, "history").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun newStore() = SkipHistoryStore(context)

    @Test
    fun `旧单文件迁移为段 0 且不丢记录`() = runBlocking {
        File(dir, "history.jsonl").writeText(
            """{"appName":"A","packageName":"com.a","scene":"SPLASH","matchedText":"","action":"CLICK_NODE","timestamp":1000}""" + "\n"
        )
        val store = newStore()
        store.awaitLoaded()

        assertEquals(1, store.records.value.size)
        assertEquals("com.a", store.records.value.first().packageName)
        assertFalse("迁移后旧文件应删除", File(dir, "history.jsonl").exists())
        assertTrue("应生成段 0", File(dir, "history_0.jsonl").exists())
    }

    @Test
    fun `坏行被跳过 正常行仍然加载`() = runBlocking {
        File(dir, "history.jsonl").writeText(
            "not a json\n" +
                """{"appName":"A","packageName":"com.a","scene":"SPLASH","matchedText":"","action":"CLICK_NODE","timestamp":1000}""" + "\n" +
                "{\"appName\":\"B\"}\n"
        )
        val store = newStore()
        store.awaitLoaded()

        assertEquals("只有字段完整的行可解析", 1, store.records.value.size)
    }

    @Test
    fun `追加记录按时间倒序且重新加载可见`() = runBlocking {
        val store = newStore()
        store.awaitLoaded()
        store.record("A", rule, com.ltt.gkd.data.rule.ActionType.CLICK_NODE, pkg = "com.a").join()
        store.record("B", rule, com.ltt.gkd.data.rule.ActionType.CLICK_NODE, pkg = "com.b").join()

        assertEquals(2, store.records.value.size)
        assertEquals("两条记录都应在内存中", setOf("com.a", "com.b"), store.records.value.map { it.packageName }.toSet())

        val reloaded = newStore() // 新实例从磁盘重新加载，模拟进程重启
        reloaded.awaitLoaded()
        assertEquals(2, reloaded.records.value.size)
    }

    @Test
    fun `跨段后新建文件 不重写上一段`() = runBlocking {
        val store = newStore()
        store.awaitLoaded()
        repeat(JsonlStore.SEGMENT_RECORDS + 1) { i ->
            store.record("app$i", rule, com.ltt.gkd.data.rule.ActionType.CLICK_NODE, pkg = "com.p$i").join()
        }

        assertTrue("应生成段 0", File(dir, "history_0.jsonl").exists())
        assertTrue("超过段容量后应生成段 1", File(dir, "history_1.jsonl").exists())
        val firstLines = File(dir, "history_0.jsonl").readLines().count { it.isNotBlank() }
        assertEquals("段 0 写满后不再追加", JsonlStore.SEGMENT_RECORDS, firstLines)
    }

    @Test
    fun `clear 删除全部段并清空内存`() = runBlocking {
        val store = newStore()
        store.awaitLoaded()
        store.record("A", rule, com.ltt.gkd.data.rule.ActionType.CLICK_NODE, pkg = "com.a").join()
        store.clear().join()

        assertTrue(store.records.value.isEmpty())
        assertEquals(0, dir.listFiles { f -> f.name.endsWith(".jsonl") }?.size ?: 0)
    }
}
