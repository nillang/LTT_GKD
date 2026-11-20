package com.ltt.gkd.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * AutomationSnapshot JSON 编解码测试（S4）。
 *
 * 特权侧与 app 侧跨进程只传 JSON，Moshi 适配器一旦缺失/字段不匹配会静默返回 null，
 * 这里用等价于真实快照的结构做往返校验，防止发布包 R8/KSP 适配器问题。
 */
class AutomationSnapshotJsonTest {

    @Test
    fun `快照 JSON 往返保留全部关键字段`() {
        val original = AutomationSnapshot(
            pkg = "com.demo",
            cls = "SplashActivity",
            width = 1080,
            height = 2400,
            elapsed = 123456L,
            nodes = listOf(
                AutomationNode(
                    index = 0,
                    text = "跳过",
                    desc = null,
                    className = "android.widget.TextView",
                    viewId = "com.demo:id/skip",
                    l = 10, t = 20, r = 110, b = 70,
                    clickable = true,
                    enabled = true,
                    visible = true,
                    parentIndex = -1
                ),
                AutomationNode(index = 1, text = null, desc = "关闭", visible = true, parentIndex = 0)
            )
        )
        val encoded = AutomationJson.encode(original)
        val decoded = AutomationJson.decode(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun `空串与非法 JSON 返回 null`() {
        assertNull(AutomationJson.decode(""))
        assertNull(AutomationJson.decode(null))
        assertNull(AutomationJson.decode("{not-json}"))
    }
}
