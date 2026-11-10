package com.ltt.gkd

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 模块依赖方向守卫（R-M9）。
 *
 * 用源码扫描代替 ArchUnit：数据层不得依赖 UI/服务/无障碍，界面层不得被服务层反向依赖。
 * 这是编译期之外的"架构约束即测试"，新增违规 import 会直接让单测失败。
 */
class ModuleDependencyTest {

    private data class SourceFile(val pkg: String, val file: File, val imports: List<String>)

    private fun sources(): List<SourceFile> {
        val root = listOf(File("src/main/kotlin"), File("app/src/main/kotlin"))
            .firstOrNull { it.isDirectory }
            ?: error("找不到 src/main/kotlin，工作目录=${System.getProperty("user.dir")}")
        return root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { file ->
                val lines = file.readLines()
                val pkg = lines.firstOrNull { it.trimStart().startsWith("package ") }
                    ?.trim()?.removePrefix("package ")?.trim().orEmpty()
                val imports = lines.filter { it.trimStart().startsWith("import ") }
                    .map { it.trim().removePrefix("import ").trim() }
                SourceFile(pkg, file, imports)
            }
            .toList()
    }

    private fun violations(predicate: (String) -> Boolean, forbidden: List<String>): List<String> =
        sources().filter { predicate(it.pkg) }.flatMap { source ->
            source.imports.filter { imp -> forbidden.any { imp.startsWith(it) } }
                .map { "${source.file.path} -> $it" }
        }

    private fun isDataLayer(pkg: String) = pkg == "com.ltt.gkd.data" || pkg.startsWith("com.ltt.gkd.data.")

    private fun isNotificationData(pkg: String) =
        pkg == "com.ltt.gkd.notification.data" || pkg.startsWith("com.ltt.gkd.notification.data.")

    @Test
    fun `数据层不得依赖服务层`() {
        val bad = violations(
            ::isDataLayer,
            listOf("com.ltt.gkd.service.", "com.ltt.gkd.accessibility.", "com.ltt.gkd.ui.")
        )
        assertTrue("数据层出现向上的依赖：\n${bad.joinToString("\n")}", bad.isEmpty())
    }

    @Test
    fun `数据层不得依赖 App 单例`() {
        val bad = violations(::isDataLayer, listOf("com.ltt.gkd.App"))
        assertTrue("数据层不应使用 App 单例：\n${bad.joinToString("\n")}", bad.isEmpty())
    }

    @Test
    fun `通知数据层不得依赖通知服务与界面`() {
        val bad = violations(
            ::isNotificationData,
            listOf("com.ltt.gkd.notification.service.", "com.ltt.gkd.notification.ui.")
        )
        assertTrue("通知数据层出现向上依赖：\n${bad.joinToString("\n")}", bad.isEmpty())
    }

    @Test
    fun `无障碍层不得依赖界面层`() {
        val bad = violations(
            { it.startsWith("com.ltt.gkd.accessibility.") },
            listOf("com.ltt.gkd.ui.", "com.ltt.gkd.notification.ui.")
        )
        assertTrue("无障碍层不应依赖界面层：\n${bad.joinToString("\n")}", bad.isEmpty())
    }

    @Test
    fun `服务层不得依赖界面层`() {
        val bad = violations(
            { it.startsWith("com.ltt.gkd.service.") },
            listOf("com.ltt.gkd.ui.")
        )
        assertTrue("服务层不应依赖界面层：\n${bad.joinToString("\n")}", bad.isEmpty())
    }
}
