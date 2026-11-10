package com.ltt.gkd.data.history

import android.content.Context
import com.ltt.gkd.data.common.JsonlStore
import com.ltt.gkd.data.rule.ActionType
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.util.globalAdapter
import com.squareup.moshi.JsonClass

/**
 * 跳过历史记录。
 *
 * 每条记录对应一次成功跳过：哪个应用、什么场景（开屏/弹窗/Banner）、
 * 命中了什么关键词、执行了什么动作、什么时间。
 *
 * 持久化：filesDir/history/history.jsonl（JSON Lines，每行一条），
 * 内存保留最近 [JsonlStore.MAX_RECORDS] 条，按时间倒序通过 [records] 暴露。
 */
@JsonClass(generateAdapter = true)  // 标记 Moshi 自动生成 JSON 适配器
data class SkipRecord(  // 跳过记录数据类
    val appName: String,  // 应用显示名
    val packageName: String,  // 应用包名
    val scene: String,        // SPLASH / POPUP / BANNER / OTHER
    val matchedText: String,  // 命中的关键词
    val action: String,  // 执行的动作名
    val timestamp: Long  // 跳过时间戳
)

/**
 * 跳过历史存储：继承 [JsonlStore] 复用 JSONL 落库 + 内存 StateFlow + 7 天趋势（§5.50）。
 *
 * 仅保留跳过专属的 [record] 业务逻辑与 [inferScene] 场景推断；落库/趋势/时间工具
 * 全部复用基类，消除与 NotificationStore 的重复代码。
 */
class SkipHistoryStore(context: Context) :  // 跳过历史存储类（继承泛型基类）
    JsonlStore<SkipRecord>(context, "history", "history.jsonl", "跳过历史已清空") {

    override val adapter = globalAdapter<SkipRecord>()  // SkipRecord 的 Moshi 适配器

    override fun timestampOf(item: SkipRecord): Long = item.timestamp  // 时间戳提取

    /** 记录一次成功跳过。应用名由调用方解析后传入（避免在无障碍线程查 PackageManager）；
     *  [pkg] 为实际事件包名：通用兜底规则的 rule.packageName 为空串，必须用实际包名落库，
     *  否则历史里"跳过了哪个 App"无法追溯（曾出现 appName=小蚕惠生活 而 packageName="" 的记录）。 */
    fun record(appName: String, rule: Rule, action: ActionType, matchedText: String? = null, pkg: String = "") =  // 记录一次跳过方法
        appendRecord(  // 复用基类"置顶 + 落库"，返回 Job 便于测试等待
            SkipRecord(  // 构造 SkipRecord
                appName = appName.ifEmpty { pkg.ifEmpty { rule.packageName } },  // 应用名为空则依次回退实际包名/规则包名
                packageName = pkg.ifEmpty { rule.packageName },  // 包名优先取实际事件包名，通用规则回退规则包名
                scene = inferScene(rule),  // 推断场景
                matchedText = matchedText ?: rule.match.text.firstOrNull().orEmpty(),  // 命中文本，缺省取规则首关键词
                action = action.name,  // 动作名
                timestamp = System.currentTimeMillis()  // 当前时间戳
            )
        )

    companion object {  // 静态常量
        /**
         * 按项目规则优先级约定推断场景：
         * 100=开屏（SPLASH），80=弹窗（POPUP），60=Banner，其余=OTHER。
         */
        fun inferScene(rule: Rule): String = when (rule.priority) {  // 按优先级推断场景
            100 -> "SPLASH"  // 开屏
            80 -> "POPUP"  // 弹窗
            60 -> "BANNER"  // Banner
            else -> "OTHER"  // 其他
        }
    }
}
