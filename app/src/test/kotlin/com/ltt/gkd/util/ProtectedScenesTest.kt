package com.ltt.gkd.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ProtectedScenes] 敏感场景判定单元测试（方案 A 的纯函数核心）。 */
class ProtectedScenesTest {

    @Test
    fun `系统设置与权限页属于敏感场景`() {
        assertTrue(ProtectedScenes.isProtected("com.android.settings"))
        assertTrue(ProtectedScenes.isProtected("com.android.settings.Settings"))
        assertTrue(ProtectedScenes.isProtected("com.android.permissioncontroller"))
        assertTrue(ProtectedScenes.isProtected("com.vivo.permissionmanager"))
    }

    @Test
    fun `银行与支付应用属于敏感场景`() {
        assertTrue(ProtectedScenes.isProtected("com.icbc"))
        assertTrue(ProtectedScenes.isProtected("com.icbc.im"))
        assertTrue(ProtectedScenes.isProtected("com.eg.android.AlipayGphone"))
        assertTrue(ProtectedScenes.isProtected("com.unionpay"))
    }

    /** 2026-12-04：i管家内置 acc_ctrl_config.json 的监控应用 + vivo 钱包（实测必删）。 */
    @Test
    fun `i管家监控应用与vivo钱包属于敏感场景`() {
        assertTrue(ProtectedScenes.isProtected("com.vivo.safecenter"))
        assertTrue(ProtectedScenes.isProtected("com.iqoo.secure"))
        assertTrue(ProtectedScenes.isProtected("com.iqoo.fileutils"))
        assertTrue(ProtectedScenes.isProtected("com.vivo.wallet"))
    }

    /** 2026-12-04 跨品牌：自动学会的应用属于敏感场景。 */
    @Test
    fun `学会的应用属于敏感场景`() {
        try {
            ProtectedScenes.learned = setOf("com.miui.securitycenter")
            assertTrue(ProtectedScenes.isProtected("com.miui.securitycenter"))
            assertFalse(ProtectedScenes.isProtected("com.miui.home"))
        } finally {
            ProtectedScenes.learned = emptySet()
        }
    }

    /** 2026-12-07：只有"仅靠学习命中"的才算学会场景（静态清单内的不参与降级与快速重试）。 */
    @Test
    fun `区分学会场景与静态清单`() {
        try {
            ProtectedScenes.learned = setOf("com.tencent.mm", "com.android.settings")
            assertTrue(ProtectedScenes.isLearnedOnly("com.tencent.mm"))
            assertFalse(ProtectedScenes.isLearnedOnly("com.android.settings"))
            assertFalse(ProtectedScenes.isLearnedOnly("com.tencent.mobileqq"))
            assertFalse(ProtectedScenes.isLearnedOnly(null))
        } finally {
            ProtectedScenes.learned = emptySet()
        }
    }

    @Test
    fun `密码管理器属于敏感场景`() {
        assertTrue(ProtectedScenes.isProtected("com.x8bit.bitwarden"))
        assertTrue(ProtectedScenes.isProtected("com.onepassword.android"))
    }

    @Test
    fun `普通应用不拦截`() {
        assertFalse(ProtectedScenes.isProtected("com.tencent.mm"))
        assertFalse(ProtectedScenes.isProtected("com.taobao.taobao"))
        assertFalse(ProtectedScenes.isProtected("com.vivo.launcher"))
    }

    @Test
    fun `空包名不拦截`() {
        assertFalse(ProtectedScenes.isProtected(null))
        assertFalse(ProtectedScenes.isProtected(""))
        assertFalse(ProtectedScenes.isProtected("   "))
    }

    @Test
    fun `相似前缀不误判`() {
        // 清单项是完整包名段前缀，不是任意子串：包含关系不应命中
        assertFalse(ProtectedScenes.isProtected("com.example.icbc.fake"))
        assertFalse(ProtectedScenes.isProtected("org.settings"))
    }
}
