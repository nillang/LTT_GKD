package com.ltt.gkd.ui.status

import com.ltt.gkd.ui.components.FoxStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 服务状态汇总（2026-12-04 UI 重构）：设置页状态卡与服务状态页共用同一个"需处理"计数。
 */
class ServiceChecksTest {

    private fun item(status: FoxStatus, optional: Boolean = false) =
        ServiceCheck(key = "k", group = CheckGroup.PERMISSION, title = "t", detail = "d", status = status, optional = optional)

    @Test
    fun `全部正常时需处理为零`() {
        assertEquals(0, ServiceChecks.pendingCount(listOf(item(FoxStatus.OK), item(FoxStatus.OK))))
    }

    @Test
    fun `未通过与未确认的必需项都算需处理`() {
        assertEquals(2, ServiceChecks.pendingCount(listOf(item(FoxStatus.WARN), item(FoxStatus.MANUAL), item(FoxStatus.OK))))
    }

    @Test
    fun `可选项不计入需处理`() {
        assertEquals(0, ServiceChecks.pendingCount(listOf(item(FoxStatus.WARN, optional = true), item(FoxStatus.MANUAL, optional = true))))
    }
}
