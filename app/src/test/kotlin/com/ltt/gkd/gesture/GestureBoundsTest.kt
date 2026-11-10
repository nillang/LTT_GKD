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
}
