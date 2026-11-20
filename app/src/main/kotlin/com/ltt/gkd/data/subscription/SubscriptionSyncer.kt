package com.ltt.gkd.data.subscription

import com.ltt.gkd.data.rule.ActionType
import com.ltt.gkd.data.rule.RuleRepository
import com.ltt.gkd.data.rule.RuleSet
import com.ltt.gkd.data.rule.RuleSource
import com.ltt.gkd.util.HttpClientHolder
import com.ltt.gkd.util.Logger
import com.ltt.gkd.util.PatternUtils
import com.ltt.gkd.util.RegexGuard
import com.ltt.gkd.util.PrivacyRedaction
import com.ltt.gkd.util.globalAdapter
import com.ltt.gkd.util.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 订阅同步器：把一个订阅源的远程规则拉取下来并落地到 subscribed 目录。
 *
 * 统一手动同步与自动更新（WorkManager）的取数逻辑，消除"双轨"：
 * - [SourceType.GIST]：走 [GistClient.fetchRuleSets]（可含多份规则文件），并被动读取该 Gist 的
 *   评论数作为"订阅数/使用量"（只读，无需鉴权）。
 * - [SourceType.URL]：直接 HTTP GET，body 解析为一份 [RuleSet]。
 *
 * 落地约定：文件名统一加 `<sourceId>__` 前缀，删除某源时按前缀清理即可，互不干扰。
 * 本类只负责"取数 + 写文件"，不触发规则仓库 reload（由调用方在共享的 App.repo 上 reload，
 * 以便界面与无障碍服务同时看到更新）。
 *
 * @param gist Gist 客户端（可注入以便测试）
 */
class SubscriptionSyncer(  // 订阅同步器类
    private val gist: GistClient = GistClient()  // Gist 客户端，默认官方
) {

    /**
     * 同步结果。
     *
     * @param success 是否成功
     * @param ruleCount 成功写入的规则条数
     * @param error 失败原因（成功时为空）
     */
    data class SyncResult(val success: Boolean, val ruleCount: Int, val error: String)  // 同步结果数据类

    /**
     * 同步单个订阅源到指定目录。
     *
     * @param source 订阅源
     * @param subscribedDir 订阅规则目录（一般为 `App.get().repo.subscribedDirFile`）
     * @return [SyncResult]；网络/解析异常都会被捕获并转为失败结果，不抛出
     */
    suspend fun sync(source: SubscriptionSource, subscribedDir: File): SyncResult = withContext(Dispatchers.IO) {  // 同步单源，运行在 IO 线程
        // B5：订阅只允许 HTTPS。旧配置里的 http 源保留但不自动同步，同步时给出明确错误。
        if (!SubscriptionUrls.isSecure(source.url)) {  // 非安全链接
            Logger.w("拒绝非 HTTPS 订阅源：${source.name}")  // 记录原因
            return@withContext SyncResult(false, 0, "仅支持 HTTPS 订阅链接")  // 返回失败
        }
        runCatchingCancellable {  // 捕获网络/磁盘/解析异常，但不吞协程取消
            val pairs: List<Pair<String, RuleSet>> = when (source.type) {  // 按类型取数，得到 (文件名 → 规则集)
                SourceType.GIST -> fetchGist(source)  // Gist 路径
                SourceType.URL -> fetchUrl(source)  // 普通 URL 路径
            }
            if (pairs.isEmpty()) return@runCatchingCancellable SyncResult(false, 0, "订阅源无有效规则")  // 空结果视为失败
            val prefix = source.id + "__"  // 源文件前缀
            val adapter = globalAdapter<RuleSet>()  // 复用同一适配器，避免逐份构造
            val written = mutableListOf<File>()  // 本次成功写入的新文件（用于最后清理陈旧文件）
            var count = 0  // 规则计数
            pairs.forEach { (fileName, rawRs) ->  // 逐份写入
                val rs = sanitizeRules(rawRs)  // 静态校验远程正则，剔除 ReDoS 风险规则
                val safeName = PatternUtils.sanitizeFileId(fileName)  // 文件名安全化
                val target = File(subscribedDir, prefix + safeName)  // 最终文件
                val tmp = File(subscribedDir, prefix + safeName + ".tmp")  // 先写临时文件，避免读到半截 JSON
                tmp.writeText(adapter.toJson(rs))  // 写临时文件
                try {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)  // 同目录 rename，原子替换旧文件
                } catch (e: IOException) {
                    tmp.delete()  // 失败清理临时文件
                    throw e  // 旧文件未被删除，保留上一次可用版本
                }
                written += target  // 记录成功写入
                count += rs.rules.size  // 累加规则数
            }
            // 新文件全部落地后才清理该源的陈旧文件，写入中途失败不会丢旧规则
            val keep = written.map { it.name }.toSet()  // 本次保留的文件名集合
            subscribedDir.listFiles { f -> f.name.startsWith(prefix) && f.name.endsWith(".json") }?.forEach {  // 遍历该源旧文件
                if (it.name !in keep) it.delete()  // 删除已不存在的规则文件
            }
            Logger.i("订阅源同步成功：${source.name}（$count 条）")  // 记录成功
            SyncResult(true, count, "")  // 返回成功
        }.getOrElse { e ->  // 异常分支（CancellationException 已在上面重抛）
            Logger.w("订阅源同步失败：${source.name}", e)  // 记录警告
            SyncResult(false, 0, e.message ?: "同步异常")  // 返回失败
        }
    }

    /**
     * 剔除远程规则中的危险内容。
     *
     * 1. 正则 ReDoS：`(a+)+` 这类嵌套量词可造成 CPU 长时间阻塞，协程超时无法中断 CPU 密集匹配，
     *    只能在编译前静态拒绝。
     * 2. BACK 动作：远程规则不得触发系统返回键（可能被用于劫持导航），统一拒绝；
     *    本地/内置规则不受此限制。
     */
    private fun sanitizeRules(rs: RuleSet): RuleSet {  // 返回过滤后的规则集
        val rejectedRegex = rs.rules.filter { rule ->  // 仅检查正则匹配规则
            rule.match.regex && rule.match.text.any { RegexGuard.violation(it) != null }
        }
        val rejectedBack = rs.rules.filter { it.action.type == ActionType.BACK }  // 远程 BACK 动作
        if (rejectedRegex.isEmpty() && rejectedBack.isEmpty()) return rs  // 全部合法，原样返回
        rejectedRegex.forEach { rule ->  // 逐条记录拒绝原因，便于订阅源维护者排查
            val why = rule.match.text.firstNotNullOfOrNull { RegexGuard.violation(it) } ?: "未知原因"
            Logger.w("拒绝订阅规则 ${rule.id}：$why")
        }
        rejectedBack.forEach { rule -> Logger.w("拒绝订阅规则 ${rule.id}：远程规则禁止 BACK 动作") }  // 记录 BACK 拒绝
        val rejectedIds = (rejectedRegex.filter { it.match.regex } + rejectedBack).map { it.id }.toSet()  // 被拒规则 ID
        return rs.copy(rules = rs.rules.filterNot { it.id in rejectedIds })  // 保留其余规则
    }

    /**
     * 同步单源并持久化结果（编排层，供 UI 与 Worker 共用）。
     *
     * 执行 [sync] → 回写 [SubscriptionStore.setSyncResult] → 成功则 [RuleRepository.reload]。
     *
     * @param source 订阅源
     * @param store 订阅源存储（回写上次同步时间/条数/错误）
     * @param repo 共享规则仓库（成功后 reload，使界面与服务同时生效）
     * @return [SyncResult]
     */
    suspend fun syncAndPersist(  // 同步单源并持久化
        source: SubscriptionSource,  // 订阅源
        store: SubscriptionStore,  // 订阅源存储
        repo: RuleRepository  // 规则仓库
    ): SyncResult {  // 返回同步结果
        val result = sync(source, repo.subscribedDirFile)  // 取数 + 写盘
        store.setSyncResult(source.id, result.ruleCount, result.error, result.success)  // 回写结果
        if (result.success) repo.reload()  // 成功则重新加载合并规则
        return result  // 返回结果
    }

    /**
     * 同步多个源并持久化（编排层）。成功的源统一在最后 reload 一次，避免多次重加载。
     *
     * @param sources 待同步的订阅源列表
     * @param store 订阅源存储
     * @param repo 共享规则仓库
     * @return (成功源数, 总源数)
     */
    suspend fun syncAll(  // 同步多源
        sources: List<SubscriptionSource>,  // 订阅源列表
        store: SubscriptionStore,  // 订阅源存储
        repo: RuleRepository  // 规则仓库
    ): Pair<Int, Int> {  // 返回 (成功数, 总数)
        var ok = 0  // 成功计数
        sources.forEach { source ->  // 遍历每个源
            val r = sync(source, repo.subscribedDirFile)  // 取数 + 写盘
            store.setSyncResult(source.id, r.ruleCount, r.error, r.success)  // 回写结果
            if (r.success) ok++  // 成功累加
        }
        if (ok > 0) repo.reload()  // 有成功则统一 reload 一次
        return ok to sources.size  // 返回成功数与总数
    }

    /** Gist 路径：拉取多份规则文件，并把 Gist 评论数作为订阅数写入每条规则。 */
    private suspend fun fetchGist(source: SubscriptionSource): List<Pair<String, RuleSet>> {  // 拉取 Gist
        val gid = SubscriptionUrls.gistId(source.url) ?: return emptyList()  // 抽取 Gist ID，失败返回空
        val list = gist.fetchRuleSets(gid)  // 拉取所有规则文件
        if (list.isEmpty()) return emptyList()  // 无规则返回空
        val subs = gist.fetchSubscriberCount(gid)  // 被动读取订阅数（评论数近似，只读免鉴权）
        return list.map { (fileName, rs) ->  // 标记来源与订阅数
            fileName to rs.copy(rules = rs.rules.map { r ->  // 逐条改写
                r.copy(source = RuleSource.SUBSCRIBED, subscribers = subs, uploaded = false)  // 订阅来源 + 订阅数 + 清除分享标记
            })
        }
    }

    /** 普通 URL 路径：GET 并把 body 解析为一份 RuleSet。 */
    private suspend fun fetchUrl(source: SubscriptionSource): List<Pair<String, RuleSet>> = withContext(Dispatchers.IO) {  // 拉取普通 URL
        val req = Request.Builder().url(source.url).build()  // 构造 GET 请求
        HttpClientHolder.client.newCall(req).execute().use { resp ->  // 执行并自动关闭响应
            if (!resp.isSuccessful) {  // HTTP 失败
                Logger.w("订阅 URL HTTP ${resp.code}: ${PrivacyRedaction.urlSummary(source.url)}")  // 只记域名+哈希前缀
                return@use emptyList()  // 返回空
            }
            val body = HttpClientHolder.readBounded(resp.body)  // 有上限读取（审查 P0-#16：无界读入可被打 OOM）
            if (body.isNullOrBlank()) return@use emptyList()  // 空体返回空
            val rs = runCatching { globalAdapter<RuleSet>().fromJson(body) }  // 解析为 RuleSet
                .getOrElse { Logger.w("订阅 URL 解析失败: ${PrivacyRedaction.urlSummary(source.url)}", it); null }  // 失败记日志返回 null
            if (rs == null) emptyList()  // 解析失败返回空
            else listOf("rules.json" to rs.copy(rules = rs.rules.map { r ->  // 成功则标记来源
                r.copy(source = RuleSource.SUBSCRIBED, uploaded = false)  // 订阅来源 + 清除分享标记
            }))
        }
    }
}
