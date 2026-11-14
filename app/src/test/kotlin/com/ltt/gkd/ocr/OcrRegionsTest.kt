package com.ltt.gkd.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [OcrRegions] 角部区域计算单元测试（§5.61）。
 *
 * 覆盖：右上/右下双角坐标、比例边界、退化尺寸、裁剪区域不越界。
 */
class OcrRegionsTest {

    @Test
    fun `常规屏幕返回右上与右下两个角`() {
        val regions = OcrRegions.corners(1440, 3200)
        assertEquals("应返回两个角部区域", 2, regions.size)
        // 右上：右侧 25% 宽（360）、顶部 35% 高（1120）
        assertEquals(OcrRegions.Region(1080, 0, 360, 1120), regions[0])
        // 右下：贴底，top = 3200 - 1120 = 2080
        assertEquals(OcrRegions.Region(1080, 2080, 360, 1120), regions[1])
    }

    @Test
    fun `右下角区域完整贴合屏幕底边`() {
        val (_, bottom) = OcrRegions.corners(1080, 2400)
        assertEquals("右下角应贴底", 2400, bottom.top + bottom.height)
        assertEquals("右下角应贴右", 1080, bottom.left + bottom.width)
    }

    @Test
    fun `两个角共用同一 left 且宽度一致`() {
        val regions = OcrRegions.corners(1440, 3200)
        assertEquals(regions[0].left, regions[1].left)
        assertEquals(regions[0].width, regions[1].width)
        assertEquals(regions[0].height, regions[1].height)
    }

    @Test
    fun `极小屏幕裁剪区域至少 1px 且不越界`() {
        val regions = OcrRegions.corners(3, 3)
        assertEquals(2, regions.size)
        regions.forEach { r ->
            assertTrue("宽至少 1px", r.width >= 1)
            assertTrue("高至少 1px", r.height >= 1)
            assertTrue("左边界不越界", r.left >= 0)
            assertTrue("上边界不越界", r.top >= 0)
            assertTrue("右边界不越界", r.left + r.width <= 3)
            assertTrue("下边界不越界", r.top + r.height <= 3)
        }
    }

    @Test
    fun `非法尺寸或比例返回空列表`() {
        assertTrue(OcrRegions.corners(0, 3200).isEmpty())
        assertTrue(OcrRegions.corners(1440, 0).isEmpty())
        assertTrue(OcrRegions.corners(-1, 3200).isEmpty())
        assertTrue(OcrRegions.corners(1440, 3200, widthRatio = 0f).isEmpty())
        assertTrue(OcrRegions.corners(1440, 3200, heightRatio = -0.1f).isEmpty())
    }

    @Test
    fun `比例超过 1 时裁剪区域收敛为全屏`() {
        val regions = OcrRegions.corners(100, 200, widthRatio = 2f, heightRatio = 2f)
        assertEquals(OcrRegions.Region(0, 0, 100, 200), regions[0])
        assertEquals(OcrRegions.Region(0, 0, 100, 200), regions[1])
    }
}
