package com.ltt.gkd.util

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** [runCatchingCancellable] 取消语义单元测试。 */
class CancellableTest {

    @Test
    fun `普通异常被捕获为失败`() {
        val result = runCatchingCancellable<Int> { throw IllegalStateException("boom") }
        assertTrue(result.isFailure)
        assertEquals("boom", result.exceptionOrNull()?.message)
    }

    @Test
    fun `取消异常继续上抛`() {
        assertThrows(CancellationException::class.java) {
            runCatchingCancellable<Int> { throw CancellationException("cancelled") }
        }
    }

    @Test
    fun `正常结果透传`() {
        assertEquals(7, runCatchingCancellable { 7 }.getOrNull())
    }
}
