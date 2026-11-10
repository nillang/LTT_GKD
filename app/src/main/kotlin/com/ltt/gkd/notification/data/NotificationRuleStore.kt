package com.ltt.gkd.notification.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ltt.gkd.data.common.JsonListStore
import com.ltt.gkd.util.globalMoshi
import com.squareup.moshi.Types

/**
 * 通知规则 DataStore 委托（文件级别，整个应用共享一个实例）。
 * 必须定义在顶层，不能放在类内部——否则会触发 "multiple DataStores active for the same file" 崩溃（红线，见 §3.9）。
 */
private val Context.notifyRulesDataStore: DataStore<Preferences> by preferencesDataStore(name = "notification_rules")  // 顶层 DataStore 委托

/**
 * 通知过滤规则存储（MVP 阶段本地规则；继承 [JsonListStore] 复用 DataStore 单键 JSON 数组机制，§5.50）。
 *
 * 仅保留规则专属的增删改查业务；decode/encode/读-改-写/短 ID 全部复用基类，
 * 消除与 SubscriptionStore 的重复代码。
 * N2 阶段接入三源合并（内置 notify.json + 订阅 CDN）时，本类演进为"本地源"实现，字段向前兼容。
 */
class NotificationRuleStore(private val context: Context) :  // 通知规则存储类（继承泛型基类）
    JsonListStore<NotificationRule>(  // 基类构造：DataStore 委托 + 键 + 列表适配器 + ID 前缀 + 日志标签
        context.notifyRulesDataStore,  // 顶层 DataStore 委托
        KEY_RULES,  // 存储键
        globalMoshi.adapter(Types.newParameterizedType(List::class.java, NotificationRule::class.java)),  // List<NotificationRule> 适配器
        "n",  // ID 前缀
        "通知规则"  // 日志标签
    ) {

    /** 规则列表 Flow（按添加顺序）。 */
    val rules = items  // 复用基类 items Flow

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

    companion object {  // 静态键
        private val KEY_RULES = stringPreferencesKey("notification_rules")  // 规则列表 JSON 键
    }
}
