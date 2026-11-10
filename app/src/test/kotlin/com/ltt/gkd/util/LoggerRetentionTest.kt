package com.ltt.gkd.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Logger 保留策略测试（D-m1 / L6）。
 *
 * 直接验证 cleanupOldLogs：按“文件名日期”清理而不是依赖启动时机，
 * 因此跨天写入调用与进程启动调用行为一致（8 天前的文件必删、第 7 天边界保留）。
 */
class LoggerRetentionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val format = SimpleDateFormat("yyyyMMdd", Locale.US)

    /** 以 2026-11-07 00:00 为“现在”，避免测试受运行时刻影响。 */
    private val now: Long = format.parse("20261107")!!.time

    private fun logFile(daysAgo: Int, suffix: String = ".log"): File {
        val day = format.format(Date(now - daysAgo.toLong() * 24 * 3600 * 1000))
        return File(tmp.root, "ltt_$day$suffix").apply { writeText("line\n") }
    }

    @Test
    fun `8 天前的日志被清理 7 天边界保留`() {
        val old = logFile(8)
        val boundary = logFile(7)
        val today = logFile(0)

        Logger.cleanupOldLogs(tmp.root, now, 7)

        assertFalse("8 天前的文件应被删除", old.exists())
        assertTrue("第 7 天边界应保留", boundary.exists())
        assertTrue("当天文件应保留", today.exists())
    }

    @Test
    fun `滚动分卷按日期前缀同样被清理`() {
        val oldVolume = logFile(9, "_2.log")
        val todayVolume = logFile(0, "_3.log")

        Logger.cleanupOldLogs(tmp.root, now, 7)

        assertFalse("过期分卷应按日期清理", oldVolume.exists())
        assertTrue("当天分卷应保留", todayVolume.exists())
    }

    @Test
    fun `无法解析日期的文件名按过期处理`() {
        val broken = File(tmp.root, "ltt_bad.log").apply { writeText("x\n") }

        Logger.cleanupOldLogs(tmp.root, now, 7)

        assertFalse("坏文件名无法证明在保留期内，应删除", broken.exists())
    }

    @Test
    fun `非日志后缀文件不受影响`() {
        val keep = File(tmp.root, "notes.txt").apply { writeText("x") }

        Logger.cleanupOldLogs(tmp.root, now, 7)

        assertTrue("非日志文件不在清理范围", keep.exists())
        assertEquals(1, tmp.root.listFiles()!!.size)
    }
}
