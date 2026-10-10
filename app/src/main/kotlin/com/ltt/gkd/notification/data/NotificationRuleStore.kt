package com.ltt.gkd.notification.data  // 声明包名，通知管理数据层所在的包

import android.content.Context  // 导入 Context，访问 DataStore
import androidx.datastore.core.DataStore  // 导入 DataStore 接口
import androidx.datastore.preferences.core.Preferences  // 导入 Preferences 数据类型
import androidx.datastore.preferences.core.edit  // 导入 edit 扩展
import androidx.datastore.preferences.core.stringPreferencesKey  // 导入字符串键构造
import androidx.datastore.preferences.preferencesDataStore  // 导入顶层 preferencesDataStore 委托
import com.ltt.gkd.util.Logger  // 导入日志工具
import com.ltt.gkd.util.globalMoshi  // 导入全局 Moshi 单例
import com.squareup.moshi.JsonAdapter  // 导入 JsonAdapter 类型
import com.squareup.moshi.Types  // 导入 Types，构造 List 的参数化类型
import kotlinx.coroutines.flow.Flow  // 导入 Flow
import kotlinx.coroutines.flow.map  // 导入 map 操作符

/**
 * 通知规则 DataStore 委托（文件级别，整个应用共享一个实例）。
 * 必须定义在顶层，不能放在类内部——否则会触发 "multiple DataStores active for the same file" 崩溃（红线，见 §3.9）。
 */
private val Context.notifyRulesDataStore: DataStore<Preferences> by preferencesDataStore(name = "notification_rules")  // 顶层 DataStore 委托

/**
 * 通知过滤规则存储（MVP 阶段本地规则；复用 SubscriptionStore 的"单键 JSON 数组"模式，§10.3）。
 *
 * 职责：规则的增删改查、启用/禁用。
 * 所有写操作都在一次 [edit] 内读-改-写整个列表，保证一致性。
 * N2 阶段接入三源合并（内置 notify.json + 订阅 CDN）时，本类演进为"本地源"实现，字段向前兼容。
 */
class NotificationRuleStore(private val context: Context) {  // 通知规则存储类

    // List<NotificationRule> 的参数化适配器：reified adapter<T>() 会丢失泛型参数，故显式用 Types 构造
    private val listAdapter: JsonAdapter<List<NotificationRule>> =  // 列表 JSON 适配器
        globalMoshi.adapter(Types.newParameterizedType(List::class.java, NotificationRule::class.java))  // 构造 List<NotificationRule> 类型

    /** 规则列表 Flow（按添加顺序）。解析失败时回退空列表，保证不崩。 */
    val rules: Flow<List<NotificationRule>> = context.notifyRulesDataStore.data.map { prefs ->  // 规则列表 Flow
        decode(prefs[KEY_RULES])  // 读取并解码
    }

    /** 解码 JSON 字符串为规则列表；空或解析失败返回空列表。 */
    private fun decode(json: String?): List<NotificationRule> =  // 解码方法
        if (json.isNullOrEmpty()) emptyList()  // 空直接返回空列表
        else runCatching { listAdapter.fromJson(json) ?: emptyList() }  // 尝试解析
            .getOrElse { Logger.w("解析通知规则列表失败", it); emptyList() }  // 失败记日志并返回空

    /** 编码规则列表为 JSON 字符串。 */
    private fun encode(list: List<NotificationRule>): String =  // 编码方法
        runCatching { listAdapter.toJson(list) }.getOrDefault("[]")  // 序列化，失败回退空数组

    /**
     * 添加一条规则。
     *
     * 自动生成规则 ID；若已存在相同 ID（编辑场景误调）则原位更新。
     *
     * @param rule 规则对象（id 由调用方传空串时此处自动生成）
     * @return 生成 ID 后的规则
     */
    suspend fun add(rule: NotificationRule): NotificationRule {  // 添加规则方法
        var result: NotificationRule? = null  // 结果暂存
        mutate { list ->  // 读-改-写
            val withId = if (rule.id.isBlank()) rule.copy(id = newId()) else rule  // ID 为空则自动生成
            val existing = list.firstOrNull { it.id == withId.id }  // 查是否已存在同 ID
            if (existing != null) {  // 已存在
                list[list.indexOf(existing)] = withId  // 原位替换
            } else {  // 不存在
                list.add(withId)  // 追加到末尾
            }
            result = withId  // 记录结果
        }
        return result ?: rule.copy(id = newId())  // 兜底返回（mutate 异常时理论不可达，保险起见）
    }

    /** 更新（整体替换）一条规则。 */
    suspend fun update(rule: NotificationRule) = mutate { list ->  // 更新规则方法
        val i = list.indexOfFirst { it.id == rule.id }  // 查下标
        if (i >= 0) list[i] = rule  // 存在则替换
    }

    /** 按 ID 删除规则。 */
    suspend fun delete(id: String) = mutate { list ->  // 删除规则方法
        list.removeAll { it.id == id }  // 移除同 ID
    }

    /** 启用/禁用某条规则。 */
    suspend fun setEnabled(id: String, enabled: Boolean) = mutate { list ->  // 切换启用状态方法
        val i = list.indexOfFirst { it.id == id }  // 查下标
        if (i >= 0) list[i] = list[i].copy(enabled = enabled)  // 更新 enabled
    }

    /** 统一的读-改-写：在一次 DataStore edit 内解码为可变列表、执行 [block]、再编码写回。 */
    private suspend fun mutate(block: (MutableList<NotificationRule>) -> Unit) {  // 读-改-写辅助方法
        context.notifyRulesDataStore.edit { prefs ->  // 单次编辑
            val list = decode(prefs[KEY_RULES]).toMutableList()  // 解码为可变列表
            block(list)  // 执行修改
            prefs[KEY_RULES] = encode(list)  // 编码写回
        }
    }

    /** 生成规则短 ID（与 SubscriptionStore.newId 同款：时间戳 36 进制 + 随机数）。 */
    private fun newId(): String = "n" + System.currentTimeMillis().toString(36) +  // 时间戳 36 进制
            (100..999).random().toString()  // 追加随机数降低同毫秒碰撞

    companion object {  // 静态键
        private val KEY_RULES = stringPreferencesKey("notification_rules")  // 规则列表 JSON 键
    }
}
