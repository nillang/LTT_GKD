package com.ltt.gkd.data.launch

import org.junit.Assert.assertEquals
import org.junit.Test

/** [AdSignalDetector] 广告信号判定单元测试。 */
class AdSignalDetectorTest {

    @Test
    fun `倒计时与跳过文案判为有广告`() {
        assertEquals(AdSignalDetector.Signal.PRESENT, AdSignalDetector.detect(listOf("5s", "跳过")))
        assertEquals(AdSignalDetector.Signal.PRESENT, AdSignalDetector.detect(listOf("3 秒", "关闭广告")))
        assertEquals(AdSignalDetector.Signal.PRESENT, AdSignalDetector.detect(listOf("Skip Ad")))
    }

    @Test
    fun `普通首页文案判为无广告`() {
        assertEquals(
            AdSignalDetector.Signal.ABSENT,
            AdSignalDetector.detect(listOf("首页", "推荐", "我的"))
        )
    }

    @Test
    fun `空控件树判为无法判断`() {
        assertEquals(AdSignalDetector.Signal.UNKNOWN, AdSignalDetector.detect(emptyList()))
        assertEquals(AdSignalDetector.Signal.UNKNOWN, AdSignalDetector.detect(listOf("  ", null)))
    }
}
