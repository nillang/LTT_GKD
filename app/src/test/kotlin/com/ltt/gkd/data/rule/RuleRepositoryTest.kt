package com.ltt.gkd.data.rule

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * RuleRepository 单元测试。
 *
 * 覆盖约束 T1 中"三源合并去重"：
 * - BUILT_IN → LOCAL → SUBSCRIBED 覆盖顺序
 * - 同 ID 规则后者覆盖前者
 * - 本地规则按 createdAt 倒序
 * - 订阅规则按 subscribers 倒序
 * - 合并后按 priority 降序
 *
 * 注意：本测试需要 Robolectric 提供模拟的 Context 与 assets 访问能力。
 */
@RunWith(RobolectricTestRunner::class)  // 使用 Robolectric 运行器
@Config(sdk = [33])  // 指定 SDK 版本
class RuleRepositoryTest {  // 测试类

    private lateinit var context: Context  // 测试用 Context
    private lateinit var repo: RuleRepository  // 待测仓库

    @Before  // 每个测试前执行
    fun setUp() {  // 初始化方法
        context = ApplicationProvider.getApplicationContext()  // 获取 Robolectric Context
        // Robolectric 4.13 的临时文件目录在 deleteRecursively 后父目录可能被清理，
        // 需要在构造 RuleRepository 前确保 filesDir 及其子目录存在
        context.filesDir.mkdirs()  // 确保根 filesDir 存在
        File(context.filesDir, RuleRepository.LOCAL_DIR_PATH).mkdirs()  // 提前创建本地规则目录
        File(context.filesDir, RuleRepository.SUBSCRIBED_DIR_PATH).mkdirs()  // 提前创建订阅规则目录
        repo = RuleRepository(context)  // 构造仓库
        // 清空本地/订阅目录，避免上次测试残留
        File(context.filesDir, RuleRepository.LOCAL_DIR_PATH).listFiles()?.forEach { it.delete() }  // 只删文件，保留目录结构
        File(context.filesDir, RuleRepository.SUBSCRIBED_DIR_PATH).listFiles()?.forEach { it.delete() }  // 只删文件，保留目录结构
    }

    @Test  // 测试方法
    fun `builtIn rules load and merge`() = runBlocking {  // 内置规则加载测试
        // assets/rules/general.json 内置 2 条规则
        repo.reload()  // 触发加载
        val builtIn = repo.builtInRules.first()  // 取内置规则
        assertTrue("内置规则应至少 1 条", builtIn.isNotEmpty())  // 断言非空
    }

    @Test  // 测试方法
    fun `local rule overrides builtIn with same id`() = runBlocking {  // 同 ID 本地覆盖内置
        repo.reload()  // 先加载内置
        // 用 universal_splash_skip 这个内置已有 ID 写一条本地规则
        val override = Rule(
            id = "universal_splash_skip",  // 与内置同 ID
            name = "测试覆盖",  // 名称
            packageName = "",  // 通用兜底
            priority = 999,  // 故意提高优先级便于验证
            author = "test",  // 作者
            createdAt = System.currentTimeMillis(),  // 创建时间
            source = RuleSource.LOCAL  // 本地来源
        )
        val ok = repo.saveLocalRule(override)  // 保存本地规则
        assertTrue("保存本地规则应成功", ok)  // 断言成功
        val merged = repo.rules.first()  // 取合并后规则
        val hit = merged.firstOrNull { it.id == "universal_splash_skip" }  // 查同 ID
        assertTrue("合并后应存在该 ID", hit != null)  // 断言存在
        assertEquals("本地版本应覆盖内置", 999, hit!!.priority)  // 断言优先级为本地值
    }

    @Test  // 测试方法
    fun `subscribed rule overrides local with same id`() = runBlocking {  // 同 ID 订阅覆盖本地
        // 测试 packageName 设为空字符串（通用兜底），避免 Robolectric 已安装应用列表过滤
        val local = Rule(
            id = "com.test.splash",  // 规则 ID
            name = "本地版",  // 名称
            packageName = "",  // 空包名（通用兜底，不参与已安装过滤）
            priority = 50,  // 优先级
            author = "local",  // 作者
            createdAt = 100L,  // 创建时间
            source = RuleSource.LOCAL  // 本地来源
        )
        repo.saveLocalRule(local)  // 保存本地
        // 准备订阅（直接写文件，加 sourceId 前缀）
        val subscribedDir = File(context.filesDir, RuleRepository.SUBSCRIBED_DIR_PATH).apply { mkdirs() }  // 订阅目录
        val rs = RuleSet(  // 构造订阅 RuleSet
            name = "测试订阅",  // 名称
            author = "sub",  // 作者
            rules = listOf(local.copy(priority = 80, source = RuleSource.SUBSCRIBED, subscribers = 5))  // 订阅版本
        )
        val json = com.ltt.gkd.util.globalMoshi.adapter(RuleSet::class.java).toJson(rs)  // 序列化
        File(subscribedDir, "s1__test.json").writeText(json)  // 写入订阅文件
        repo.reload()  // 重新加载
        val merged = repo.rules.first()  // 取合并后规则
        val hit = merged.firstOrNull { it.id == "com.test.splash" }  // 查同 ID
        assertTrue("合并后应存在该 ID", hit != null)  // 断言存在
        assertEquals("订阅版本应覆盖本地", 80, hit!!.priority)  // 断言优先级为订阅值
        assertEquals(
            "覆盖关系应记录为订阅来源",
            RuleSource.SUBSCRIBED,
            repo.overrides.first()["com.test.splash"]
        )  // 断言 UI 标注用的覆盖关系
    }

    @Test  // 测试方法
    fun `batch save writes all and merges once`() = runBlocking {  // 批量保存（R-M1）
        val rules = (1..3).map { i ->  // 三条本地规则
            Rule(id = "batch_$i", name = "批量$i", packageName = "", priority = i * 10, author = "t", createdAt = i.toLong())
        }
        assertEquals("三条都应写入", 3, repo.saveLocalRules(rules))  // 批量保存
        val merged = repo.rules.first()  // 合并结果
        assertTrue("批量规则应全部可见", rules.all { r -> merged.any { it.id == r.id } })  // 断言
    }

    @Test  // 测试方法
    fun `merged rules sorted by priority desc`() = runBlocking {  // 合并后按 priority 降序
        repo.saveLocalRule(Rule(id = "a", name = "A", priority = 10, author = "t", createdAt = 1L))  // 低优
        repo.saveLocalRule(Rule(id = "b", name = "B", priority = 100, author = "t", createdAt = 2L))  // 高优
        repo.saveLocalRule(Rule(id = "c", name = "C", priority = 50, author = "t", createdAt = 3L))  // 中优
        repo.reload()  // 重新加载
        val merged = repo.rules.first()  // 取合并后规则
        // 找到本地的三条
        val localIds = merged.filter { it.id in listOf("a", "b", "c") }  // 过滤出测试规则
        assertEquals("应有 3 条", 3, localIds.size)  // 断言数量
        // 验证按 priority 降序
        assertEquals("第一条应 priority 最大", 100, localIds[0].priority)  // 断言最大
        assertEquals("最后一条应 priority 最小", 10, localIds[2].priority)  // 断言最小
    }

    // ---- 容错解析回归（26110753）：坏规则只跳过该条，不能让加载/启动失败 ----

    private fun writeLocalJson(fileName: String, body: String) {
        File(context.filesDir, RuleRepository.LOCAL_DIR_PATH).resolve(fileName).writeText(body)
    }

    @Test
    fun `rule missing required field is skipped without throwing`() = runBlocking {
        writeLocalJson("bad_missing.json", """
            {"name":"t","version":1,"rules":[
              {"id":"good_rule","name":"ok"},
              {"id":"bad_missing_rule","packageName":"com.x"}
            ]}
        """.trimIndent())
        repo.reload()
        assertEquals(listOf("good_rule"), repo.localRules.first().map { it.id })
    }

    @Test
    fun `rule with unknown extra field is skipped without throwing`() = runBlocking {
        writeLocalJson("bad_extra.json", """
            {"name":"t","version":1,"rules":[
              {"id":"good_rule","name":"ok"},
              {"id":"extra_field_rule","name":"ok","unknownField":123}
            ]}
        """.trimIndent())
        repo.reload()
        assertEquals(listOf("good_rule"), repo.localRules.first().map { it.id })
    }

    @Test
    fun `rule with wrong field type is skipped without throwing`() = runBlocking {
        writeLocalJson("bad_type.json", """
            {"name":"t","version":1,"rules":[
              {"id":"good_rule","name":"ok"},
              {"id":"type_error_rule","name":"ok","priority":"high"}
            ]}
        """.trimIndent())
        repo.reload()
        assertEquals(listOf("good_rule"), repo.localRules.first().map { it.id })
    }

    @Test
    fun `empty rules array loads as empty without throwing`() = runBlocking {
        writeLocalJson("empty.json", """{"name":"empty","version":1,"rules":[]}""")
        repo.reload()
        assertEquals(0, repo.localRules.first().size)
    }

    @Test
    fun `old version ruleset is skipped without throwing`() = runBlocking {
        writeLocalJson("old_version.json", """
            {"name":"old","version":0,"rules":[{"id":"old_rule","name":"ok"}]}
        """.trimIndent())
        repo.reload()
        assertEquals(0, repo.localRules.first().size)
    }
}
