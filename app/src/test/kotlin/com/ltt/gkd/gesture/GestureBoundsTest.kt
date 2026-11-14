package com.ltt.gkd.gesture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [GestureBounds] 边界校验单元测试。 */
class GestureBoundsTest {

    @Test
    fun `屏幕内坐标合法`() {
        assertTrue(GestureBounds.isInside(0f, 0f, 1080, 2400))
        assertTrue(GestureBounds.isInside(1079.5f, 2399.5f, 1080, 2400))
    }

    @Test
    fun `负坐标非法`() {
        assertFalse(GestureBounds.isInside(-1f, 100f, 1080, 2400))
        assertFalse(GestureBounds.isInside(100f, -0.1f, 1080, 2400))
    }

    @Test
    fun `右边界与下边界按像素索引判为越界`() {
        assertFalse(GestureBounds.isInside(1080f, 100f, 1080, 2400))
        assertFalse(GestureBounds.isInside(100f, 2400f, 1080, 2400))
    }

    @Test
    fun `非有限值与零尺寸屏幕非法`() {
        assertFalse(GestureBounds.isInside(Float.NaN, 100f, 1080, 2400))
        assertFalse(GestureBounds.isInside(100f, Float.POSITIVE_INFINITY, 1080, 2400))
        assertFalse(GestureBounds.isInside(100f, 100f, 0, 2400))
    }

    // ---- §5.61：过大容器判定（从 GestureSimulator 抽出的纯函数） ----

    @Test
    fun `接近全屏宽且够高判为过大容器`() {
        // 1440×3200 屏幕上，1300×1200 占宽 90%、占高 37.5%
        assertTrue(GestureBounds.tooLarge(1300, 1200, 1440, 3200))
    }

    @Test
    fun `恰好命中阈值判为过大容器`() {
        // 宽 0.85（1224）、高 0.35（1120）为闭区间边界
        assertTrue(GestureBounds.tooLarge(1224, 1120, 1440, 3200))
    }

    @Test
    fun `只有宽大但不够高不算容器`() {
        // 列表项：整屏宽但高度很小，属于正常可点行而非大卡片
        assertFalse(GestureBounds.tooLarge(1440, 300, 1440, 3200))
    }

    @Test
    fun `只有高但不够宽不算容器`() {
        // 侧边栏：够高但不占宽
        assertFalse(GestureBounds.tooLarge(600, 3000, 1440, 3200))
    }

    @Test
    fun `小跳过按钮不算容器`() {
        // 右下角"跳过"胶囊典型尺寸
        assertFalse(GestureBounds.tooLarge(180, 80, 1440, 3200))
    }

    @Test
    fun `尺寸非法时不影响点击`() {
        assertFalse(GestureBounds.tooLarge(0, 0, 1440, 3200))
        assertFalse(GestureBounds.tooLarge(-10, 100, 1440, 3200))
        assertFalse(GestureBounds.tooLarge(1300, 1200, 0, 3200))
        assertFalse(GestureBounds.tooLarge(1300, 1200, 1440, 0))
    }
}
