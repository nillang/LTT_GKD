package com.ltt.gkd.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Logger 并发回归测试。
 *
 * 异步消费路径与 E 级同步写入路径共用同一把文件锁；时间格式改用线程安全的
 * DateTimeFormatter，避免多线程同时格式化时行内容被写坏。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LoggerConcurrencyTest {

    @Test
    fun `并发同步与异步写入不丢不重且行格式完整`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Logger.resetForTest()
        Logger.init(context)
        Logger.clear(context)
        Thread.sleep(300L) // 等异步清理完成

        val tag = "concurrent-${System.currentTimeMillis()}"
        val threads = 6
        val perThread = 40
        val expected = threads * perThread
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        repeat(threads) { t ->
            pool.submit {
                start.await()
                repeat(perThread) { i ->
                    // 混合两条写入路径：E 走同步落盘，I 走 Channel 异步落盘
                    if (i % 5 == 0) Logger.e("$tag-t$t-$i") else Logger.i("$tag-t$t-$i")
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue("并发写入线程未在超时内结束", pool.awaitTermination(20, TimeUnit.SECONDS))

        val entries = awaitSnapshot(tag, expected)
        assertEquals("并发写入不应丢条目", expected, entries.size)
        assertEquals("seq 必须唯一", expected, entries.map { it.seq }.distinct().size)

        val lines = awaitFileLines(context, tag, expected)
        assertEquals("落盘行数应与写入次数一致", expected, lines.size)
        val linePattern = Regex("^\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3} [VDIWE] ")
        lines.forEach { line ->
            assertTrue("并发写入把日志行写坏了：$line", linePattern.containsMatchIn(line))
        }
    }

    private fun awaitSnapshot(tag: String, expected: Int): List<Logger.LogEntry> {
        val deadline = System.currentTimeMillis() + 10_000L
        var matched = emptyList<Logger.LogEntry>()
        while (System.currentTimeMillis() < deadline) {
            matched = Logger.snapshot().filter { it.message.startsWith(tag) }
            if (matched.size >= expected) break
            Thread.sleep(50L)
        }
        return matched
    }

    private fun awaitFileLines(context: Context, tag: String, expected: Int): List<String> {
        val deadline = System.currentTimeMillis() + 10_000L
        var matched = emptyList<String>()
        while (System.currentTimeMillis() < deadline) {
            matched = Logger.listLogFiles(context)
                .flatMap { file -> runCatching { file.readLines() }.getOrDefault(emptyList()) }
                .filter { it.contains(tag) }
            if (matched.size >= expected) break
            Thread.sleep(50L)
        }
        return matched
    }
}
