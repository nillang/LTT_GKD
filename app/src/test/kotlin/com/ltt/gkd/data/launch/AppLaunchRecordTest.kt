package com.ltt.gkd.data.launch

import com.ltt.gkd.util.globalAdapter
import org.junit.Assert.assertEquals
import org.junit.Test

/** [AppLaunchRecord] 旧记录兼容与口径版本单元测试。 */
class AppLaunchRecordTest {

    @Test
    fun `缺失 classifierVersion 的旧记录解析为 1`() {
        val json = """{"appName":"旧应用","packageName":"com.old","status":"NOT_SKIPPED","timestamp":1000}"""
        val rec = globalAdapter<AppLaunchRecord>().fromJson(json)!!
        assertEquals(1, rec.classifierVersion)
    }

    @Test
    fun `新记录保留 classifierVersion 2`() {
        val json = """{"appName":"新应用","packageName":"com.new","status":"NO_AD_CONFIRMED","timestamp":2000,"classifierVersion":2}"""
        val rec = globalAdapter<AppLaunchRecord>().fromJson(json)!!
        assertEquals(2, rec.classifierVersion)
        assertEquals(AppLaunchStore.STATUS_NO_AD_CONFIRMED, rec.status)
    }
}
