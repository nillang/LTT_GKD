package com.ltt.gkd.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 开屏闸门测试（D-m5）。
 *
 * 闸门只回答“是否值得 OCR”，不参与规则匹配；宁可少识别也不在信息流页面空转截图。
 */
class SplashGateTest {

    @Test
    fun `零节点不触发 OCR`() {
        assertEquals(SplashGate.Decision.SKIP, SplashGate.decide(0, 0, false))
    }

    @Test
    fun `节点过多视为内容页直接跳过`() {
        assertEquals(SplashGate.Decision.SKIP, SplashGate.decide(61, 2, true))
    }

    @Test
    fun `稀疏且有一个可点击节点允许 OCR`() {
        assertEquals(SplashGate.Decision.OCR, SplashGate.decide(20, 1, false))
    }

    @Test
    fun `可点击节点过多拒绝全屏 OCR`() {
        assertEquals(SplashGate.Decision.SKIP, SplashGate.decide(40, 9, false))
    }

    @Test
    fun `无点击但有 WebView 只允许非全屏`() {
        assertEquals(SplashGate.Decision.SKIP_FULL_SCREEN, SplashGate.decide(30, 0, true))
    }

    @Test
    fun `无点击且无 WebView 不触发 OCR`() {
        assertEquals(SplashGate.Decision.SKIP, SplashGate.decide(30, 0, false))
    }
}
