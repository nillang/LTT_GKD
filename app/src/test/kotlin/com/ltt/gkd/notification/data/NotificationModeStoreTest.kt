package com.ltt.gkd.notification.data

import android.content.Context // 导入 Context，Robolectric 提供
import androidx.test.core.app.ApplicationProvider // 导入 ApplicationProvider
import com.ltt.gkd.notification.engine.IncomingNotification // 导入通知快照
import com.ltt.gkd.notification.engine.NotificationFilterEngine // 导入引擎（组装结果端到端验证）
import org.junit.Assert.assertEquals // 导入断言：相等
import org.junit.Assert.assertNotNull // 导入断言：非空
import org.junit.Assert.assertNull // 导入断言：空
import org.junit.Assert.assertTrue // 导入断言：真
import org.junit.Before // 导入 Before 注解
import org.junit.Test // 导入 Test 注解
import org.junit.runner.RunWith // 导入 Runner 注解
import org.robolectric.RobolectricTestRunner // 导入 Robolectric 运行器
import org.robolectric.annotation.Config // 导入 Robolectric 配置

/**
 * NotificationModeStore 单元测试（§10.5 N2-a 任务①②⑥）。
 *
 * 覆盖：
 * - 内置模式库 assets 解析（真实 notify_modes.json，3 模式结构完整，§5.46 观察模式移除）
 * - assemble 组装语义：actionOverride 覆盖 / 用户规则优先级提升 / 模式缺失回退
 * - 端到端：组装结果喂引擎 → 观察模式 LOG_ONLY / 智能模式 SILENCE / 用户规则胜过预置
 */
@RunWith(RobolectricTestRunner::class) // 使用 Robolectric 运行器（需读 assets）
@Config(sdk = [33]) // 指定 SDK 版本
class NotificationModeStoreTest {

    private lateinit var context: Context // 测试用 Context
    private lateinit var store: NotificationModeStore // 待测模式存储
    private val engine = NotificationFilterEngine() // 引擎（端到端验证）

    @Before // 每个测试前执行
    fun setUp() { // 初始化方法
        context = ApplicationProvider.getApplicationContext() // 获取 Robolectric Context
        store = NotificationModeStore(context) // 构造模式存储（懒加载 assets）
    }

    private fun userRule( // 用户规则工厂
        id: String = "user_test", // 规则 ID
        keywords: List<String> = listOf("用户词"), // 关键词
        action: NotificationActionType = NotificationActionType.LOG_ONLY, // 动作
        priority: Int = 50 // 优先级
    ) = NotificationRule(id = id, name = "用户规则", keywords = keywords, action = action, priority = priority)

    // ---------- 任务①：内置模式库解析 ----------

    @Test
    fun `内置模式库解析出三个模式`() {
        val modes = store.modes // 读模式列表
        assertEquals(3, modes.size) // 恰好 3 模式（§5.46 观察模式移除）
        assertEquals(listOf("smart", "standard", "strict"), modes.map { it.id }) // ID 与顺序
        assertTrue(modes.all { it.rules.isNotEmpty() }) // 每个模式都有预置规则
    }

    @Test
    fun `智能与严格模式无动作覆盖`() {
        assertNull(store.mode("smart")?.actionOverride) // 智能模式不覆盖
        assertNull(store.mode("standard")?.actionOverride) // 标准模式不覆盖
    }

    @Test
    fun `严格模式带有切换警示文案`() {
        val warnings = store.mode("strict")?.warnings // 取警示
        assertNotNull(warnings) // 严格模式必须有警示
        assertTrue(warnings!!.contains("验证码")) // 警示中说明护栏保护
    }

    @Test
    fun `不存在的模式返回 null 且组装回退仅用户规则`() {
        assertNull(store.mode("nonexistent")) // 不存在的模式为 null
        val user = userRule() // 一条用户规则
        val assembled = store.assemble("nonexistent", listOf(user)) // 用不存在模式组装
        assertEquals(1, assembled.size) // 预置回退为空，仅剩用户规则
        assertEquals("user_test", assembled.first().id) // 且是用户规则本身
    }

    // ---------- 任务②：assemble 组装语义 ----------

    @Test
    fun `智能模式组装后预置规则保持原动作`() {
        val assembled = store.assemble("smart", emptyList()) // 智能模式组装
        assertTrue(assembled.all { it.action == NotificationActionType.SILENCE }) // 词库预置动作原样生效
    }

    @Test
    fun `用户规则优先级被提升 1000`() {
        val user = userRule(priority = 50) // 用户规则原优先级 50
        val assembled = store.assemble("smart", listOf(user)) // 智能模式组装
        val boosted = assembled.first { it.id == "user_test" } // 找到用户规则
        assertEquals(1050, boosted.priority) // 提升后 1050
        assertTrue(assembled.filter { it.id != "user_test" }.all { it.priority < boosted.priority }) // 高于一切预置
    }

    @Test
    fun `用户规则与预置规则同池并存`() {
        val assembled = store.assemble("standard", listOf(userRule())) // 标准模式 + 1 用户规则
        assertEquals(store.mode("standard")!!.rules.size + 1, assembled.size) // 总数 = 预置 + 用户
    }

    // ---------- 任务②③ 端到端：组装结果喂引擎 ----------

    @Test
    fun `端到端智能模式静默营销通知`() {
        val rules = store.assemble("smart", emptyList()) // 智能模式规则
        val hit = engine.evaluate(rules, IncomingNotification(packageName = "com.x", title = "限时优惠券来了")) // 营销通知
        assertNotNull(hit) // 命中
        assertEquals(NotificationActionType.SILENCE, hit!!.action) // 动作静默
    }

    @Test
    fun `端到端反向护栏优先于一切规则`() {
        val rules = store.assemble("strict", listOf(userRule(keywords = listOf("验证码"), action = NotificationActionType.SILENCE))) // 严格模式 + 用户恶意静默验证码规则
        // 通知同时含营销词与护栏词：护栏必须胜出（含用户规则的 SILENCE 也不生效）
        val hit = engine.evaluate(rules, IncomingNotification(packageName = "com.x", title = "您的验证码 123456，限时优惠券活动")) 
        assertNull(hit) // 护栏强制放行——任何规则都不可拦
    }

    @Test
    fun `端到端用户规则胜过预置词库`() {
        // 用户建 LOG_ONLY 规则观察某营销词，预置词库会对同一词 SILENCE——用户意图（更高优先级）胜出
        val user = userRule(id = "user_watch", keywords = listOf("优惠券"), action = NotificationActionType.LOG_ONLY, priority = 50) // 用户规则
        val rules = store.assemble("smart", listOf(user)) // 智能模式组装
        val hit = engine.evaluate(rules, IncomingNotification(packageName = "com.x", title = "限时优惠券")) // 命中用户观察词
        assertEquals("user_watch", hit?.id) // 用户规则胜出（非预置 preset_smart_*）
        assertEquals(NotificationActionType.LOG_ONLY, hit!!.action) // 用户动作生效
    }
}
