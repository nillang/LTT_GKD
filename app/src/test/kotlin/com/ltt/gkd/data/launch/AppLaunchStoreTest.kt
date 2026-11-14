package com.ltt.gkd.data.launch

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 开屏记录落盘回归测试。
 *
 * 现场问题：广告跳过成功，但开屏记录页没有该条。两个代码原因在此固化：
 * 1) 该包名尚无打开记录时，[AppLaunchStore.markSkipped] 以前直接忽略（idx < 0），
 *    跳过成功被静默丢弃；
 * 2) 进程刚启动时历史加载与 [AppLaunchStore.onOpened] 并发，load 会用磁盘旧列表覆盖新记录。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppLaunchStoreTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val launchFile = File(context.filesDir, "launch/launch.jsonl")

    @Before
    fun resetFile() {
        launchFile.parentFile?.mkdirs()
        launchFile.writeText("")
    }

    @Test
    fun `跳过成功但缺打开记录时补写一条已跳过记录`() {
        val store = AppLaunchStore(context)
        store.markSkipped("com.bilibili", "哔哩哔哩")
        val rec = awaitRecord(store, "com.bilibili")
        assertEquals(AppLaunchStore.STATUS_SKIPPED, rec.status)
        assertEquals("哔哩哔哩", rec.appName)
        assertTrue("补写记录必须落盘", launchFile.readText().contains("com.bilibili"))
    }

    @Test
    fun `先记录打开再标记跳过时只保留一条记录`() {
        val store = AppLaunchStore(context)
        store.onOpened("哔哩哔哩", "com.bilibili")
        awaitRecord(store, "com.bilibili")
        store.markSkipped("com.bilibili", "哔哩哔哩")
        val rec = awaitRecord(store, "com.bilibili") { it.status == AppLaunchStore.STATUS_SKIPPED }
        assertEquals(AppLaunchStore.STATUS_SKIPPED, rec.status)
        assertEquals("同一包名不应因补写逻辑产生重复记录", 1, store.records.value.count { it.packageName == "com.bilibili" })
    }

    @Test
    fun `历史加载完成后写入的新记录不会被旧列表覆盖`() {
        launchFile.writeText(
            """{"appName":"旧应用","packageName":"com.old","status":"SKIPPED","timestamp":1000,"classifierVersion":2}""" + "\n"
        )
        val store = AppLaunchStore(context)
        store.onOpened("哔哩哔哩", "com.bilibili")
        val rec = awaitRecord(store, "com.bilibili")
        assertEquals(AppLaunchStore.STATUS_UNDETERMINED, rec.status)
        assertEquals("历史记录仍需保留", 1, store.records.value.count { it.packageName == "com.old" })
    }

    @Test
    fun `白名单应用打开记录写入白名单状态并落盘`() { // §5.63
        val store = AppLaunchStore(context)
        store.onWhitelisted("主题", "com.bbk.theme")
        val rec = awaitRecord(store, "com.bbk.theme")
        assertEquals(AppLaunchStore.STATUS_WHITELISTED, rec.status)
        assertEquals("主题", rec.appName)
        awaitFileContains(AppLaunchStore.STATUS_WHITELISTED) // 内存先更新，落盘在协程内随后完成
    }

    @Test
    fun `白名单记录可被后续跳过结论覆盖`() { // §5.63：用户一键加入跳过后再次打开
        val store = AppLaunchStore(context)
        store.onWhitelisted("主题", "com.bbk.theme")
        awaitRecord(store, "com.bbk.theme")
        store.markSkipped("com.bbk.theme", "主题")
        val rec = awaitRecord(store, "com.bbk.theme") { it.status == AppLaunchStore.STATUS_SKIPPED }
        assertEquals(AppLaunchStore.STATUS_SKIPPED, rec.status)
    }

    private fun awaitRecord(
        store: AppLaunchStore,
        pkg: String,
        predicate: (AppLaunchRecord) -> Boolean = { true }
    ): AppLaunchRecord {
        repeat(100) {
            store.records.value.firstOrNull { it.packageName == pkg && predicate(it) }?.let { return it }
            Thread.sleep(50L)
        }
        throw AssertionError("5 秒内未产生该包名记录：$pkg")
    }

    /** 轮询等待记录文件出现目标内容（追加写盘与内存更新是两步）。 */
    private fun awaitFileContains(text: String) {
        repeat(100) {
            if (launchFile.readText().contains(text)) return
            Thread.sleep(50L)
        }
        throw AssertionError("5 秒内未写入文件：$text")
    }
}
