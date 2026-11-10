package com.ltt.gkd.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 日志内存缓冲回归测试。
 *
 * 曾经 [Logger.init] 的消费循环在落盘后又调用一次 addToMemBuffer，
 * 导致同一条日志以相同 seq 在 [Logger.snapshot] 里出现两次；
 * 日志页 LazyColumn 以 seq 为 key，重复 key 会抛 IllegalArgumentException 直接闪退。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LoggerSnapshotTest {

    @Test
    fun `同一条日志在内存缓冲中只出现一次`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Logger.init(context)
        Logger.clear(context)
        val tag = "snapshot-regression-${System.currentTimeMillis()}"
        repeat(20) { Logger.i("$tag-$it") }
        // 等异步写盘消费循环处理完队列：旧实现会在这里把 20 条再插入内存缓冲一次
        Thread.sleep(2_000L)
        val matched = Logger.snapshot().filter { it.message.startsWith(tag) }
        assertEquals("每条日志只应进入内存缓冲一次", 20, matched.size)
        assertEquals("seq 必须唯一，否则 LazyColumn 重复 key 崩溃", 20, matched.map { it.seq }.distinct().size)
    }
}
