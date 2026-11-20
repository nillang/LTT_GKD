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

    /**
     * 回归（审查 P0-#8）：旧的正则 `\d{1,3}` 让"包含 1~3 位数字"的普通文案全部命中广告信号，
     * 首页价格/角标/步数这类文本几乎必然带数字，导致 ABSENT 路径不可达、统计向 NOT_SKIPPED 漂移。
     */
    @Test
    fun `普通数字文案不再误判为广告`() {
        assertEquals(
            AdSignalDetector.Signal.ABSENT,
            AdSignalDetector.detect(listOf("99+", "今日步数 1234", "2024", "满99减20"))
        )
        // 纯数字角标仍视为倒计时
        assertEquals(AdSignalDetector.Signal.PRESENT, AdSignalDetector.detect(listOf("5")))
    }

    @Test
    fun `空控件树判为无法判断`() {
        assertEquals(AdSignalDetector.Signal.UNKNOWN, AdSignalDetector.detect(emptyList()))
        assertEquals(AdSignalDetector.Signal.UNKNOWN, AdSignalDetector.detect(listOf("  ", null)))
    }
}
