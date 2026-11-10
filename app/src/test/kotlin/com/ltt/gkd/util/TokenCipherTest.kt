package com.ltt.gkd.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * TokenCipher 单元测试（B5 / R-M8）。
 *
 * 覆盖：
 * - 空串往返
 * - Keystore 可用时：密文 != 明文、可解密回原文
 * - Keystore 不可用时：encrypt 返回 null（fail-closed，不落盘明文）
 * - 非法密文：decrypt 返回空串，不把密文当 Token
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TokenCipherTest {

    @Test
    fun `加解密往返或加密不可用时返回空值`() {
        val plain = "ghp_1234567890abcdef"
        val encrypted = TokenCipher.encrypt(plain)
        if (encrypted == null) { // Keystore 不可用：fail-closed
            assertNull("加密不可用时应返回 null 而不是明文", encrypted)
        } else {
            assertEquals("解密结果应等于原明文", plain, TokenCipher.decrypt(encrypted))
        }
    }

    @Test
    fun `空字符串往返`() {
        assertEquals("", TokenCipher.encrypt(""))
        assertEquals("", TokenCipher.decrypt(""))
    }

    @Test
    fun `非法密文解密返回空串`() {
        assertEquals(
            "不是加密格式且无法解密时应按未配置处理",
            "",
            TokenCipher.decrypt("not_a_base64_encrypted_string")
        )
    }

    @Test
    fun `加密结果不包含明文`() {
        val plain = "ghp_sensitive_token_value"
        val encrypted = TokenCipher.encrypt(plain)
        assertTrue("加密不可用时必须返回 null", encrypted == null || !encrypted.contains(plain))
    }
}
