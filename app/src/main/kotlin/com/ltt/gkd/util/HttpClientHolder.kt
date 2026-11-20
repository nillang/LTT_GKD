package com.ltt.gkd.util

import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.Buffer
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 全局共享 OkHttpClient 单例。
 *
 * 复用连接池 + Dispatcher，避免多个模块各自创建客户端导致资源浪费。
 * - GistClient（GitHub Gist 订阅）
 * - RuleSubscriptionService（普通 HTTP 订阅）
 */
object HttpClientHolder {

    /**
     * 单次响应体的读取上限（4 MiB）。
     *
     * 审查 P0-#16：`body.string()` 无上限读入内存，恶意/损坏的订阅源可以直接把应用打 OOM。
     * 正常规则文件远小于该上限（最大的一套内置规则约几十 KB）。
     */
    const val MAX_RESPONSE_BYTES = 4L * 1024 * 1024

    /**
     * 全局共享的 [OkHttpClient] 单例，首次访问时通过 lazy 初始化。
     *
     * 配置：连接/写入超时 15s、读取超时 30s，并在网络异常时自动重试。
     */
    val client: OkHttpClient by lazy { // 延迟初始化的共享客户端，首次访问时构建
        OkHttpClient.Builder() // 构造 OkHttpClient
            .connectTimeout(15, TimeUnit.SECONDS) // 连接超时
            .readTimeout(30, TimeUnit.SECONDS)   // 读取超时（订阅源可能较慢）
            .writeTimeout(15, TimeUnit.SECONDS) // 写入超时
            .retryOnConnectionFailure(true)      // 网络抖动时自动重试
            // 审查 P0-#19：订阅入口只校验了首个 URL 的 scheme，OkHttp 默认仍会跟随
            // https→http 的降级重定向，规则内容会以明文回传。应用拦截器只跑一次、
            // 看不到重定向后的请求；网络拦截器对每次实际请求都执行，是唯一能兜住的位置。
            .addNetworkInterceptor { chain ->
                val url = chain.request().url // 本次实际请求的 URL（已含重定向）
                if (!url.isHttps) { // 任何非 HTTPS 的实际请求
                    throw IOException("拒绝非 HTTPS 请求：${url.host}") // 直接失败，不发出明文请求
                }
                chain.proceed(chain.request()) // 继续
            }
            .build() // 构建客户端
    }

    /**
     * 有上限地读取响应体（审查 P0-#16）。
     *
     * 不使用 `ResponseBody.string()`：它对未知长度（chunked）响应会无限读入内存。
     * 这里按块读取并累计，超过 [maxBytes] 立即放弃。
     *
     * @param body 响应体（可为 null）
     * @param maxBytes 上限字节数
     * @return UTF-8 文本；body 为空或超过上限返回 null
     */
    fun readBounded(body: ResponseBody?, maxBytes: Long = MAX_RESPONSE_BYTES): String? {
        if (body == null) return null // 无响应体
        val declared = body.contentLength() // 声明长度（chunked 为 -1）
        if (declared > maxBytes) { // 声明超限：连读都不读
            Logger.w("响应体过大（声明 $declared 字节 > 上限 $maxBytes），已拒绝读取")
            return null
        }
        return runCatching {
            val source = body.source() // Okio 数据源
            val buffer = Buffer() // 累积缓冲
            var total = 0L // 已读字节数
            while (true) {
                val read = source.read(buffer, 8192L) // 每次最多 8KB
                if (read == -1L) break // 流结束
                total += read // 累计
                if (total > maxBytes) { // 实际超限（chunked 无法预知）
                    Logger.w("响应体超过上限 $maxBytes 字节，已中断读取")
                    return null // 放弃
                }
            }
            buffer.readString(Charsets.UTF_8) // 转文本
        }.getOrElse {
            Logger.w("响应体读取失败", it)
            null
        }
    }
}
