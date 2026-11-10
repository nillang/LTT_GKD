package com.ltt.gkd

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * release 混淆路径静态守卫。
 *
 * 现场四个问题曾怀疑 R8/混淆裁掉反射/序列化符号；这里固化 release 必须保留的最小 keep 规则，
 * 防止后续调整 proguard 时把 Moshi 序列化类、应用入口与无障碍服务裁掉。
 */
class ReleaseKeepRulesTest {

    @Test
    fun `release keep 规则必须保留 Moshi 序列化类与应用入口`() {
        val rules = findFile("proguard-rules.pro")
        val text = rules.readText()
        assertTrue("必须保留 @JsonClass 序列化类", text.contains("-keep @com.squareup.moshi.JsonClass class *"))
        assertTrue("必须保留 App 入口", text.contains("-keep class com.ltt.gkd.App"))
        assertTrue("必须保留无障碍服务", text.contains("-keep class com.ltt.gkd.service.SkipAccessibilityService"))
    }

    @Test
    fun `release 必须开启 R8`() {
        val gradle = findFile("build.gradle.kts").readText()
        assertTrue("release 构建必须保持 minifyEnabled = true", gradle.contains("isMinifyEnabled = true"))
    }

    private fun findFile(name: String): File {
        // 单元测试工作目录可能是仓库根目录或 app 模块目录，两处都探测
        val candidates = listOf(File("app/$name"), File(name))
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("找不到 $name，工作目录=${File(".").absolutePath}")
    }
}
