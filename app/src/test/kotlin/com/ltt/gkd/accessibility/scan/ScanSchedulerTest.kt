package com.ltt.gkd.accessibility.scan

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 合并式扫描调度：执行中的请求不丢弃，合并为一次补扫（最新者胜）；代数变化后的请求/节拍作废。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanSchedulerTest {

    private class Recorder {
        val triggers = ArrayList<String>()
        val starts = ArrayList<Long>()
        val ends = ArrayList<Long>()
    }

    private fun TestScope.scheduler(rec: Recorder, gen: () -> Long = { 1L }) =
        ScanScheduler(backgroundScope, gen) { r ->
            rec.starts.add(testScheduler.currentTime)
            rec.triggers.add(r.trigger)
            delay(100) // 模拟一轮扫描耗时
            rec.ends.add(testScheduler.currentTime)
        }

    /** backgroundScope 的协程不会被 advanceUntilIdle 推进，显式推进虚拟时间。 */
    private fun TestScope.settle() {
        advanceTimeBy(10_000)
        runCurrent()
    }

    private fun req(trigger: String, gen: Long = 1L) = ScanRequest("p", null, trigger, gen)

    @Test
    fun `空闲时立即执行`() = runTest {
        val rec = Recorder()
        scheduler(rec).request(req("ws"))
        runCurrent()
        assertEquals(listOf("ws"), rec.triggers)
    }

    @Test
    fun `执行中的多个请求合并为一次补扫且取最新`() = runTest {
        val rec = Recorder()
        val s = scheduler(rec)
        s.request(req("first"))
        runCurrent()
        s.request(req("a"))
        s.request(req("b"))
        s.request(req("c"))
        settle()
        assertEquals(listOf("first", "c"), rec.triggers)
        assertEquals(2, s.coalescedCount)
    }

    @Test
    fun `补扫之间至少间隔120ms`() = runTest {
        val rec = Recorder()
        val s = scheduler(rec)
        s.request(req("first"))
        runCurrent()
        s.request(req("next"))
        settle()
        assertTrue(rec.starts[1] - rec.ends[0] >= 120)
    }

    @Test
    fun `代数变化的请求不执行`() = runTest {
        val rec = Recorder()
        scheduler(rec, gen = { 2L }).request(req("stale", gen = 1L))
        settle()
        assertEquals(emptyList<String>(), rec.triggers)
    }

    @Test
    fun `代数变化后节拍不再触发`() = runTest {
        val rec = Recorder()
        var gen = 1L
        val s = scheduler(rec) { gen }
        s.armBeats("p", null, generation = 1L, foregroundAt = 0L) { testScheduler.currentTime }
        gen = 2L
        settle()
        assertEquals(emptyList<String>(), rec.triggers)
    }

    @Test
    fun `节拍按偏移触发`() = runTest {
        val rec = Recorder()
        val s = scheduler(rec)
        s.armBeats("p", null, generation = 1L, foregroundAt = 0L) { testScheduler.currentTime }
        settle()
        assertEquals(listOf(300L, 800L, 1500L, 2500L, 4000L), rec.starts)
        assertTrue(rec.triggers.all { it == "beat" })
    }

    @Test
    fun `已过去的节拍不补发`() = runTest {
        val rec = Recorder()
        val s = scheduler(rec)
        advanceTimeBy(1000)
        s.armBeats("p", null, generation = 1L, foregroundAt = 0L) { testScheduler.currentTime }
        settle()
        assertEquals(listOf(1500L, 2500L, 4000L), rec.starts)
    }
}
