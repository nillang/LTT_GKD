package com.ltt.gkd.data.subscription

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ltt.gkd.data.common.JsonListStore
import com.ltt.gkd.util.globalMoshi
import com.squareup.moshi.Types

/**
 * 全局订阅源 DataStore 委托（文件级别，整个应用共享一个实例）。
 * 必须定义在顶层，不能放在类内部——否则会触发 "multiple DataStores active for the same file" 崩溃（见开发文档 §3.2）。
 */
private val Context.subsDataStore: DataStore<Preferences> by preferencesDataStore(name = "subscriptions")  // 顶层 DataStore 委托

/**
 * 订阅源存储：持久化"多个订阅源"的列表（继承 [JsonListStore] 复用 DataStore 单键 JSON 数组机制，§5.50）。
 *
 * 仅保留订阅专属的 URL 去重/类型识别/同步结果回写业务；decode/encode/读-改-写/短 ID
 * 全部复用基类，消除与 NotificationRuleStore 的重复代码。
 */
class SubscriptionStore(private val context: Context) :  // 订阅源存储类（继承泛型基类）
    JsonListStore<SubscriptionSource>(  // 基类构造：DataStore 委托 + 键 + 列表适配器 + ID 前缀 + 日志标签
        context.subsDataStore,  // 顶层 DataStore 委托
        KEY_SOURCES,  // 存储键
        globalMoshi.adapter(Types.newParameterizedType(List::class.java, SubscriptionSource::class.java)),  // List<SubscriptionSource> 适配器
        "s",  // ID 前缀
        "订阅源"  // 日志标签
    ) {

    /** 订阅源列表 Flow（按添加顺序）。 */
    val sources = items  // 复用基类 items Flow

    /**
     * 添加一个订阅源。
     *
     * 自动生成内部 ID（用于规则文件前缀），并按 URL 识别 [SourceType]。
     * 若已存在相同 URL 的源，则复用其 ID 更新名称（避免重复添加）。
     *
     * @param name 显示名称
     * @param url 订阅链接（Gist 链接/ID 或普通 URL）
     * @return 新增或更新后的订阅源
     */
    suspend fun add(name: String, url: String): SubscriptionSource {  // 添加订阅源方法
        val trimmed = url.trim()  // 去空白
        val type = SubscriptionUrls.detectType(trimmed)  // 识别类型
        var result: SubscriptionSource? = null  // 结果暂存
        mutate { list ->  // 读-改-写
            val existing = list.firstOrNull { it.url.trim() == trimmed }  // 查是否已存在同 URL
            val source = existing?.copy(name = name.ifBlank { existing.name }, type = type)  // 已存在则更新名称/类型
                ?: SubscriptionSource(  // 否则新建
                    id = newId(),  // 生成 ID
                    name = name.ifBlank { defaultName(trimmed, type) },  // 名称缺省用链接推断
                    url = trimmed,  // 链接
                    type = type  // 类型
                )
            if (existing != null) {  // 更新已有
                list[list.indexOf(existing)] = source  // 原位替换
            } else {  // 追加新源
                list.add(source)  // 加到末尾
            }
            result = source  // 记录结果
        }
        return result ?: SubscriptionSource(id = newId(), name = name, url = trimmed, type = type)  // 兜底返回
    }

    /** 更新（整体替换）一个订阅源。 */
    suspend fun update(source: SubscriptionSource) = mutate { list ->  // 更新源方法
        val i = list.indexOfFirst { it.id == source.id }  // 查下标
        if (i >= 0) list[i] = source  // 存在则替换
    }

    /** 按 ID 删除订阅源。 */
    suspend fun delete(id: String) = mutate { list ->  // 删除源方法
        list.removeAll { it.id == id }  // 移除同 ID
    }

    /** 启用/禁用某个源。 */
    suspend fun setEnabled(id: String, enabled: Boolean) = mutate { list ->  // 切换启用状态方法
        val i = list.indexOfFirst { it.id == id }  // 查下标
        if (i >= 0) list[i] = list[i].copy(enabled = enabled)  // 更新 enabled
    }

    /**
     * 回写同步结果（上次同步时间/规则数/错误）。
     *
     * @param id 源 ID
     * @param ruleCount 本次同步规则条数（失败时传 0 或保持原值由调用方决定）
     * @param error 错误信息；为空表示成功
     * @param success 是否成功（成功才更新 lastSyncAt 与 lastRuleCount）
     */
    suspend fun setSyncResult(id: String, ruleCount: Int, error: String, success: Boolean) = mutate { list ->  // 回写同步结果方法
        val i = list.indexOfFirst { it.id == id }  // 查下标
        if (i >= 0) {  // 找到源
            val s = list[i]  // 取出
            list[i] = if (success) {  // 成功
                s.copy(lastSyncAt = System.currentTimeMillis(), lastRuleCount = ruleCount, lastError = "")  // 更新时间/条数，清空错误
            } else {  // 失败
                s.copy(lastError = error)  // 仅记录错误
            }
        }
    }

    /** 依据链接推断缺省名称。 */
    private fun defaultName(url: String, type: SourceType): String = when (type) {  // 缺省名称
        SourceType.GIST -> "Gist " + (SubscriptionUrls.gistId(url)?.take(8) ?: "")  // Gist 用短 ID
        SourceType.URL -> url.substringAfterLast('/').ifBlank { "订阅源" }  // URL 用末段
    }

    companion object {  // 静态键
        private val KEY_SOURCES = stringPreferencesKey("subscription_sources")  // 订阅源列表 JSON 键
    }
}
