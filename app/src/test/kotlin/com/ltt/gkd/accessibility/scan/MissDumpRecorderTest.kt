package com.ltt.gkd.accessibility.scan

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

/** 漏跳现场记录：配额（同应用每天 3 份）与精简节点表格式。屏幕高 3200。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MissDumpRecorderTest {

    private var now = 0L
    private lateinit var rec: MissDumpRecorder

    private fun at(day: Int, hour: Int): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, day, hour, 0, 0)
    }.timeInMillis

    @Before
    fun setup() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("miss_dump_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        now = at(3, 10)
        rec = MissDumpRecorder(prefs) { now }
    }

    private fun v(text: String?, top: Int, id: String? = null) =
        NodeView(text, null, id, Rect4(100, top, 300, top + 60), Rect4(100, top, 300, top + 60), true)

    @Test
    fun `同应用当天最多三份`() {
        repeat(3) { assertTrue(rec.shouldDump("p")); rec.record("p") }
        assertFalse(rec.shouldDump("p"))
        assertTrue(rec.shouldDump("other"))
    }

    @Test
    fun `跨日重新计数`() {
        repeat(3) { rec.record("p") }
        now = at(4, 9)
        assertTrue(rec.shouldDump("p"))
    }

    @Test
    fun `只保留上下四分之一区域的节点`() {
        val out = rec.format("p", listOf(v("顶部", 100), v("中间", 1500), v("底部", 3000)), screenH = 3200)
        assertTrue("顶部" in out)
        assertTrue("底部" in out)
        assertFalse("中间" in out)
    }

    @Test
    fun `无文本无ID且不可点击的节点不记录`() {
        val out = rec.format("p", listOf(v(null, 100)), screenH = 3200)
        assertTrue(out.endsWith("n=0"))
    }

    @Test
    fun `单份最多60个节点且文本截断20字`() {
        val views = (0 until 80).map { v("长".repeat(30) + "\n尾", 100) }
        val out = rec.format("p", views, screenH = 3200)
        assertTrue(out.contains("n=60"))
        assertFalse(out.contains("长".repeat(21)))
        assertFalse(out.contains("\n"))
    }

    @Test
    fun `记录ID末段与区域`() {
        val out = rec.format("p", listOf(v(null, 100, id = "tv_count")), screenH = 3200)
        assertTrue(out.contains("tv_count"))
        assertTrue(out.contains("100,100,300,160"))
    }
}
