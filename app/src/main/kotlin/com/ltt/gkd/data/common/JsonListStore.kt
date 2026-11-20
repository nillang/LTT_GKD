package com.ltt.gkd.data.common

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.ltt.gkd.util.Logger
import com.squareup.moshi.JsonAdapter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * DataStore 单键 JSON 数组存储泛型基类（§5.50 提取，规则/订阅共用）。
 *
 * 模板方法模式：封装"DataStore 单键存 JSON 数组 + decode/encode + 读-改-写 + 短 ID 生成"
 * 这一套通用机制，子类只需提供 DataStore 委托、键、列表适配器与 ID 前缀即可复用，
 * 消除 NotificationRuleStore 与 SubscriptionStore 的重复代码。
 *
 * DataStore 委托仍必须由子类在文件顶层声明（A4 红线：每个文件仅一个 DataStore 委托、
 * 必须定义在顶层），本基类仅接收委托实例。
 *
 * @param T 元素类型（如 NotificationRule / SubscriptionSource）
 * @param dataStore 顶层 DataStore 委托实例（子类文件声明）
 * @param key 存储 JSON 数组的字符串键
 * @param listAdapter List&lt;T&gt; 的 Moshi 适配器
 * @param idPrefix 生成短 ID 的前缀（如 "n" / "s"）
 * @param logTag 解析失败日志标签（如"通知规则" / "订阅源"）
 */
abstract class JsonListStore<T>(  // DataStore JSON 数组存储基类
    private val dataStore: DataStore<Preferences>,  // DataStore 实例
    private val key: Preferences.Key<String>,  // 存储键
    private val listAdapter: JsonAdapter<List<T>>,  // 列表适配器
    private val idPrefix: String,  // ID 前缀
    private val logTag: String  // 日志标签
) {

    /** 元素列表 Flow（按存储顺序）。解析失败回退空列表，保证不崩。 */
    val items: Flow<List<T>> = dataStore.data.map { prefs ->  // 列表 Flow
        decode(prefs[key])  // 读取并解码
    }

    /** 解码 JSON 字符串为列表；空或解析失败返回空列表。 */
    protected fun decode(json: String?): List<T> =  // 解码方法
        if (json.isNullOrEmpty()) emptyList()  // 空直接返回空列表
        else runCatching { listAdapter.fromJson(json) ?: emptyList() }  // 尝试解析
            .getOrElse { Logger.w("解析${logTag}列表失败", it); emptyList() }  // 失败记日志并返回空

    /**
     * 严格解码（审查 P0-#18）：空值返回空列表，**有内容但解析失败返回 null**。
     *
     * 读路径可以用 [decode] 回退空列表（UI 不能崩），但写路径绝不能用回退值——
     * 否则 decode 失败后的任何 mutate 都会把空列表写回，永久覆盖全部订阅源/通知规则。
     */
    private fun decodeStrict(json: String?): List<T>? =  // 解码方法（失败返回 null）
        if (json.isNullOrEmpty()) emptyList()  // 空直接返回空列表
        else runCatching { listAdapter.fromJson(json) ?: emptyList() }  // 尝试解析
            .getOrElse { Logger.w("解析${logTag}列表失败", it); null }  // 失败返回 null，由调用方拒绝写回

    /** 编码列表为 JSON 字符串。 */
    protected fun encode(list: List<T>): String =  // 编码方法
        runCatching { listAdapter.toJson(list) }.getOrDefault("[]")  // 序列化，失败回退空数组

    /** 统一的读-改-写：在一次 DataStore edit 内解码为可变列表、执行 [block]、再编码写回。 */
    protected suspend fun mutate(block: (MutableList<T>) -> Unit) {  // 读-改-写辅助方法
        var refused = false // 是否因解码失败拒绝写回
        dataStore.edit { prefs ->  // 单次编辑
            val decoded = decodeStrict(prefs[key]) // 严格解码
            if (decoded == null) { // 原内容存在但解不开
                refused = true // 标记
                Logger.w("解析${logTag}列表失败，已拒绝本次写回（避免用空列表覆盖原数据）") // 关键日志
                return@edit // 不修改任何键
            }
            val list = decoded.toMutableList()  // 转为可变列表
            block(list)  // 执行修改
            prefs[key] = encode(list)  // 编码写回
        }
        if (refused) { // 写回被拒绝：不抛异常，调用方行为与"修改未生效"一致
            Logger.w("${logTag}写入被拒绝：存储内容损坏，请先在界面导出/清理后再操作") // 留痕
        }
    }

    /** 生成短 ID（时间戳 36 进制 + 随机数，降低同毫秒碰撞）。 */
    protected fun newId(): String = idPrefix + System.currentTimeMillis().toString(36) +  // 前缀 + 时间戳 36 进制
            (100..999).random().toString()  // 追加随机数
}
