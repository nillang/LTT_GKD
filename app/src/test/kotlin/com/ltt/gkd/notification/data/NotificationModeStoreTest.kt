package com.ltt.gkd.notification.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ltt.gkd.notification.engine.IncomingNotification
import com.ltt.gkd.notification.engine.NotificationFilterEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
    fun `内置模式库规则字段完整`() {
        store.modes.forEach { mode ->
            assertTrue("${mode.id} 模式应有规则", mode.rules.isNotEmpty())
            mode.rules.forEach { r ->
                assertTrue("规则 id 不能为空", r.id.isNotBlank())
                assertTrue("规则 name 不能为空: ${r.id}", r.name.isNotBlank())
                assertTrue("规则优先级不得为负: ${r.id}", r.priority >= 0)
                // 预置规则不得无条件全拦：至少限定一项（关键词/渠道/包名/渠道名/标准分类）
                assertTrue("规则关键词列表不能为 null: ${r.id}", r.keywords.isNotEmpty() || r.channelId.isNotEmpty() || r.packageName.isNotEmpty() ||
                    r.channelNameKeywords.isNotEmpty() || r.categories.isNotEmpty())
                // 渠道 ID 既可能是纯数字（小黑盒 109361），也可能是字符串（CONTENT / content_recommend），只校验非空白
                if (r.channelId.isNotEmpty()) assertTrue("渠道 ID 不能是空白: ${r.id}", r.channelId.isNotBlank())
            }
        }
    }

    @Test
    fun `小黑盒渠道规则只加 109361 且优先于应用级`() {
        listOf("smart", "standard").forEach { modeId ->
            val rules = store.mode(modeId)!!.rules.filter { it.packageName == "com.max.xiaoheihe" }
            val channelRules = rules.filter { it.channelId == "109361" }
            assertEquals("$modeId 应有且仅有一条 109361 渠道规则", 1, channelRules.size)
            val channel = channelRules.single()
            assertTrue("渠道规则不应带关键词", channel.keywords.isEmpty())
            assertEquals(NotificationActionType.SILENCE, channel.action)
            assertTrue("渠道规则优先级应高于应用级规则", channel.priority > rules.filter { it.channelId.isEmpty() }.maxOf { it.priority })
            assertTrue("不得新增 109356/109365/109363 渠道规则",
                rules.none { it.channelId in setOf("109356", "109365", "109363") })
        }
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

    // ---------- 2026-12-04 vivo 推送分类（VPushChannel_N 编号各应用统一） ----------

    private fun vivo(channel: String, title: String = "普通内容") =
        IncomingNotification(packageName = "com.any.app", channelId = channel, title = title)

    @Test
    fun `三个模式都静默vivo运营与推荐消息`() {
        for (mode in listOf("smart", "standard", "strict")) {
            val rules = store.assemble(mode, emptyList())
            assertNotNull("$mode 运营消息", engine.evaluate(rules, vivo("VPushChannel_0")))
            assertNotNull("$mode 推荐消息", engine.evaluate(rules, vivo("VPushChannel_6")))
        }
    }

    @Test
    fun `精彩消息只在标准与严格模式静默`() {
        assertNull(engine.evaluate(store.assemble("smart", emptyList()), vivo("VPushChannel_4")))
        assertNotNull(engine.evaluate(store.assemble("standard", emptyList()), vivo("VPushChannel_4")))
        assertNotNull(engine.evaluate(store.assemble("strict", emptyList()), vivo("VPushChannel_4")))
    }

    @Test
    fun `vivo系统消息与即时消息不按渠道静默`() {
        for (mode in listOf("smart", "standard", "strict")) {
            val rules = store.assemble(mode, emptyList())
            assertNull("$mode 系统消息", engine.evaluate(rules, vivo("VPushChannel_1", "欠费提醒")))
            assertNull("$mode 即时消息", engine.evaluate(rules, vivo("VPushChannel_2", "你有一条新消息")))
        }
    }

    /** 跨品牌：渠道 ID 未知（小米/华为/三星等），只凭渠道名或标准分类识别营销。 */
    @Test
    fun `三个模式都按渠道名与标准分类静默营销`() {
        fun other(channelName: String = "", category: String = "") =
            IncomingNotification(packageName = "com.any.app", channelId = "unknown_id", title = "普通内容", channelName = channelName, category = category)
        for (mode in listOf("smart", "standard", "strict")) {
            val rules = store.assemble(mode, emptyList())
            assertNotNull("$mode 运营", engine.evaluate(rules, other(channelName = "运营消息")))
            assertNotNull("$mode 营销", engine.evaluate(rules, other(channelName = "营销推送")))
            assertNotNull("$mode promo", engine.evaluate(rules, other(category = "promo")))
            assertNull("$mode 系统", engine.evaluate(rules, other(channelName = "系统消息")))
            assertNull("$mode 聊天", engine.evaluate(rules, other(channelName = "新消息通知", category = "msg")))
        }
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
