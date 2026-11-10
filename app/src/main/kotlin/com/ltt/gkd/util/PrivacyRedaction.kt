package com.ltt.gkd.util

import java.security.MessageDigest

/**
 * 隐私摘要。
 *
 * 通知正文、OCR 文本、Token 等原始内容不得落盘。需要定位问题时改用
 * “长度 + 哈希前缀”，既能对比同一条文本，又无法还原原文。
 */
object PrivacyRedaction {

    /** 摘要文本的最大长度，超过截断，避免把长文写进日志。 */
    private const val PREFIX_LEN = 12

    /** 返回 `len=N sha=abcdef123456` 形式的摘要；null/空白返回 `empty`。 */
    fun summary(raw: CharSequence?): String {
        if (raw == null) return "empty"
        val text = raw.toString()
        if (text.isBlank()) return "empty"
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        val hex = digest.toHexString().take(PREFIX_LEN)
        return "len=${text.length} sha=$hex"
    }

    /**
     * URL 摘要：只保留域名 + 整个 URL 的哈希前缀，路径/查询串一律不落盘。
     *
     * 订阅地址可能带有 token、私有仓库路径等敏感信息，日志里只需要能区分"是哪个源"。
     */
    fun urlSummary(raw: String?): String {
        if (raw.isNullOrBlank()) return "empty"
        val host = runCatching { java.net.URI(raw).host }.getOrNull()
            ?: runCatching { java.net.URI(raw).rawAuthority }.getOrNull()?.substringAfter('@')
            ?: "unknown"
        return "host=$host ${summary(raw)}"
    }

    private fun ByteArray.toHexString(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            if (v < 0x10) sb.append('0')
            sb.append(Integer.toHexString(v))
        }
        return sb.toString()
    }
}
