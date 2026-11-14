package com.ltt.gkd.data.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [WhitelistStore] 默认白名单口径与迁移逻辑单元测试（§5.62）。
 *
 * 覆盖：关键界面匹配、v1→v2 迁移剔除系统应用、用户手动项保留、幂等性。
 */
class WhitelistDefaultsTest {

    /** 模拟本机：系统应用与关键界面混合，含带广告的系统商城/主题。 */
    private val installed = listOf(
        "com.bbk.appstore",  // vivo 商城（系统应用，自带开屏广告）
        "com.bbk.theme",  // vivo 主题（系统应用，自带开屏广告）
        "com.bbk.launcher2",  // vivo 桌面（关键界面）
        "com.vivo.permissionmanager",  // vivo 权限管理（关键界面）
        "com.android.settings",  // 设置（关键界面）
        "com.android.settings.intelligence",  // 设置子包（前缀命中关键界面）
        "com.tencent.mm",  // 三方应用
        "com.ltt.gkd",  // 本应用
    )

    private val systemPkgs = setOf(
        "com.bbk.appstore",
        "com.bbk.theme",
        "com.bbk.launcher2",
        "com.vivo.permissionmanager",
        "com.android.settings",
        "com.android.settings.intelligence",
    )

    @Test
    fun `关键界面命中精确包名与子包前缀`() {
        val critical = WhitelistStore.defaultPackages(installed)
        assertTrue(critical.contains("com.bbk.launcher2"))
        assertTrue(critical.contains("com.vivo.permissionmanager"))
        assertTrue(critical.contains("com.android.settings"))
        assertTrue("子包应通过前缀命中", critical.contains("com.android.settings.intelligence"))
    }

    @Test
    fun `自带广告的系统商城与主题不属于关键界面`() {
        val critical = WhitelistStore.defaultPackages(installed)
        assertFalse("vivo 商城必须参与跳过", critical.contains("com.bbk.appstore"))
        assertFalse("vivo 主题必须参与跳过", critical.contains("com.bbk.theme"))
    }

    @Test
    fun `单包名关键界面判定与清单一致`() { // §5.63：记录页据此过滤误导性快捷入口
        assertTrue(WhitelistStore.isCriticalPackage("com.android.settings"))
        assertTrue("子包也应命中", WhitelistStore.isCriticalPackage("com.android.settings.intelligence"))
        assertTrue(WhitelistStore.isCriticalPackage("com.bbk.launcher2"))
        assertFalse(WhitelistStore.isCriticalPackage("com.bbk.theme"))
        assertFalse(WhitelistStore.isCriticalPackage("com.tencent.mm"))
    }

    @Test
    fun `迁移剔除旧版自动加入的非关键系统应用`() {
        // v1 白名单：所有系统应用 + 用户手动加入的微信
        val existing = systemPkgs + "com.tencent.mm"
        val migrated = WhitelistStore.mergeDefaults(existing, installed, systemPkgs)
        assertFalse("旧版自动加入的商城应被剔除", migrated.contains("com.bbk.appstore"))
        assertFalse("旧版自动加入的主题应被剔除", migrated.contains("com.bbk.theme"))
        assertTrue("关键界面保留", migrated.contains("com.bbk.launcher2"))
        assertTrue("用户手动加入的三方应用保留", migrated.contains("com.tencent.mm"))
    }

    @Test
    fun `全新安装时只写入关键界面`() {
        val migrated = WhitelistStore.mergeDefaults(emptySet(), installed, systemPkgs)
        assertEquals(
            setOf(
                "com.bbk.launcher2",
                "com.vivo.permissionmanager",
                "com.android.settings",
                "com.android.settings.intelligence",
            ),
            migrated
        )
    }

    @Test
    fun `迁移幂等且非系统应用不受影响`() {
        val existing = setOf("com.tencent.mm", "com.bbk.theme")
        val once = WhitelistStore.mergeDefaults(existing, installed, systemPkgs)
        val twice = WhitelistStore.mergeDefaults(once, installed, systemPkgs)
        assertEquals(once, twice)
        assertTrue(once.contains("com.tencent.mm"))
    }

    @Test
    fun `未安装的关键界面不会凭空写入`() {
        val migrated = WhitelistStore.mergeDefaults(
            emptySet(),
            listOf("com.tencent.mm"),
            emptySet()
        )
        assertTrue("无关键界面时结果为空", migrated.isEmpty())
    }
}
