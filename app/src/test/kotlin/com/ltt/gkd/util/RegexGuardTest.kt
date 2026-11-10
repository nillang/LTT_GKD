package com.ltt.gkd.util

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** [RegexGuard] 远程正则安全校验单元测试。 */
class RegexGuardTest {

    @Test
    fun `正常正则通过`() {
        assertNull(RegexGuard.violation("^\\d+s$"))
        assertNull(RegexGuard.violation("跳过|关闭广告"))
    }

    @Test
    fun `嵌套量词被拒`() {
        assertNotNull(RegexGuard.violation("(a+)+"))
        assertNotNull(RegexGuard.violation("(.*)*"))
        assertNotNull(RegexGuard.violation("(a{2,})+"))
    }

    @Test
    fun `超长正则被拒`() {
        assertNotNull(RegexGuard.violation("a".repeat(RegexGuard.MAX_PATTERN_LENGTH + 1)))
    }
}
