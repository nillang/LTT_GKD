package com.ltt.gkd.util

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Token 加密工具：使用 Android Keystore + AES-GCM。
 *
 * - 密钥存储在硬件安全区域（TEE/StrongBox），应用进程不可读取
 * - 加密结果以 Base64(iv + ciphertext) 形式存入 DataStore
 * - fail-closed：Keystore 不可用或加解密异常时不落盘明文/不把密文当 Token 使用
 */
object TokenCipher {

    private const val KEYSTORE_ALIAS = "ltt_gkd_token_key" // Keystore 中密钥的别名，固定值保证加解密使用同一密钥
    private const val TRANSFORMATION = "AES/GCM/NoPadding" // 加密算法/模式/填充：AES-GCM 无填充
    private const val GCM_TAG_BITS = 128 // GCM 认证标签位数（128 位为最强强度）
    private const val IV_BYTES = 12 // GCM 推荐 IV 长度 12 字节（96 位）
    /**
     * 密文版本前缀（审查 P0-#15）。
     *
     * 旧实现靠"Base64 解码后长度 ≥ 12 字节"区分密文与旧版明文，而 GitHub PAT
     * （ghp_ + 36 位，恰好是合法 Base64、解码 30 字节）会被误判为密文 → GCM 解密失败
     * → 返回空串 → 老用户升级后 Token 静默丢失。加显式前缀后不再靠长度猜。
     */
    private const val PREFIX_V1 = "v1:" // 版本前缀

    /**
     * 获取或创建 Keystore 中的 AES 密钥。
     *
     * 流程：先尝试从 AndroidKeyStore 读取已有密钥；若不存在则调用 [generateKey] 生成。
     * 任何异常（如设备不支持 Keystore）均返回 null，调用方据此拒绝落盘明文。
     *
     * @return 已有或新建的 [SecretKey]；失败返回 null
     */
    private fun getOrCreateKey(): SecretKey? = try { // 入口：尝试获取或生成密钥，表达式函数体
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) } // 获取 AndroidKeyStore 实例并初始化加载
        (ks.getEntry(KEYSTORE_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey // 读取已有密钥条目并取出 secretKey
            ?: generateKey() // 不存在则生成新密钥
    } catch (e: Exception) {
        com.ltt.gkd.util.Logger.w("Keystore 密钥获取失败，Token 将不被存储", e) // 异常时打 warn 日志
        null // 返回 null 触发上层降级
    }

    /**
     * 在 AndroidKeyStore 中生成新的 AES-256-GCM 密钥。
     *
     * 密钥用途为加密 + 解密，使用 GCM 模式、无填充，密钥长度 256 位。
     * 生成的密钥由 Keystore 托管，私钥材料不可被应用进程读出。
     *
     * @return 新生成的 [SecretKey]
     */
    private fun generateKey(): SecretKey { // 入口：生成新 AES-256-GCM 密钥
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore") // 创建 AES 密钥生成器，绑定 AndroidKeyStore provider
        gen.init( // 配置密钥生成参数
            KeyGenParameterSpec.Builder( // 构造参数规范
                KEYSTORE_ALIAS, // 绑定别名
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT // 用途：加密 + 解密
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM) // 设置 GCM 分组模式
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE) // 设置无填充
                .setKeySize(256) // 密钥长度 256 位
                .build() // 构建参数规范
        )
        return gen.generateKey() // 生成并返回密钥
    }

    /**
     * 加密 Token。
     *
     * 使用 AES-GCM 加密明文，IV 由 Cipher 自动生成，最终返回 `Base64(iv + 密文)` 字符串。
     * **fail-closed（R-M8）**：Keystore 不可用或加密异常时返回 null，调用方不得退化为明文落盘。
     *
     * @param plain 待加密的明文 Token
     * @return Base64 编码的 `iv + 密文`；加密不可用返回 null
     */
    fun encrypt(plain: String): String? { // 入口：加密 Token
        if (plain.isEmpty()) return "" // 空字符串直接返回，无需加密
        val key = getOrCreateKey() ?: return null // 拿不到密钥：拒绝落盘明文
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION) // 创建 AES/GCM/NoPadding Cipher
            cipher.init(Cipher.ENCRYPT_MODE, key) // 初始化为加密模式
            val iv = cipher.iv // GCM 每次加密生成随机 IV
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8)) // 加密明文为字节数组
            val combined = iv + ct // 拼接 IV 与密文，便于解密时一并取回
            PREFIX_V1 + Base64.encodeToString(combined, Base64.NO_WRAP) // 带版本前缀的 Base64（无换行）
        } catch (e: Exception) {
            com.ltt.gkd.util.Logger.w("Token 加密失败，拒绝明文落盘", e) // 加密失败：fail-closed
            null // 返回 null，由调用方丢弃本次写入
        }
    }

    /**
     * 解密 Token。
     *
     * 兼容三种存量形态：
     * 1. `v1:` 前缀：当前版本密文，解不开返回空串（fail-closed，不把密文当 Token）；
     * 2. 无前缀且能通过 GCM 认证：上一版本的旧密文，正常返回明文；
     * 3. 无前缀且解不开：旧版明文（含 GitHub PAT 这类"长得像 Base64"的 Token），原样返回。
     *
     * 旧实现对第 3 种走"长度 ≥12 字节即当密文"的猜测，导致 PAT 被误判后静默清空（审查 P0-#15）。
     *
     * @param stored 存储中的 `v1:` 密文、旧版密文或旧版明文
     * @return 解密后的明文；当前版本密文不可解密时返回空串
     */
    fun decrypt(stored: String): String { // 入口：解密 Token
        if (stored.isEmpty()) return "" // 空字符串直接返回
        val key = getOrCreateKey() ?: return "" // 拿不到密钥：视为不可用，返回空而非密文
        if (stored.startsWith(PREFIX_V1)) { // 当前版本密文
            return decryptGcm(stored.removePrefix(PREFIX_V1), key) ?: run { // 解密
                com.ltt.gkd.util.Logger.w("Token 解密失败，按未配置处理") // 记录失败（不带密文）
                "" // fail-closed：绝不把密文当 Token
            }
        }
        // 无前缀：区分"旧版明文"与"旧版密文"，同时守住"损坏密文返回空串"的既有契约。
        // 判据是结构而非猜测：本应用的密文必然是标准 Base64（字母表不含 `_`），
        // 而 GitHub 各代 Token 前缀都带下划线（ghp_ / github_pat_ / gho_ / ghu_ / ghs_），
        // 因此旧明文一定会在这里解码失败 → 原样返回；能解码且长度够的才按旧密文尝试解密。
        val decoded = runCatching { Base64.decode(stored, Base64.NO_WRAP) }.getOrNull()
        if (decoded == null || decoded.size <= IV_BYTES) return stored // 旧版明文（或明显不是密文）
        return decryptGcm(stored, key) ?: run { // 形似密文但认证失败
            com.ltt.gkd.util.Logger.w("Token 解密失败（旧版密文损坏），按未配置处理")
            "" // fail-closed：不把损坏密文当 Token
        }
    }

    /**
     * AES-GCM 解密（无版本前缀的纯 Base64 载荷）。
     *
     * @return 明文；格式不符、认证失败或解密异常时返回 null（由调用方决定降级策略）
     */
    private fun decryptGcm(base64Payload: String, key: SecretKey): String? { // 无前缀载荷解密
        return try {
            val combined = Base64.decode(base64Payload, Base64.NO_WRAP) // Base64 解码为字节数组
            if (combined.size <= IV_BYTES) return null // 不足 IV + 一个密文块：不可能是密文
            val iv = combined.copyOfRange(0, IV_BYTES) // 前 12 字节为 IV
            val ct = combined.copyOfRange(IV_BYTES, combined.size) // 其余为密文
            val cipher = Cipher.getInstance(TRANSFORMATION) // 创建 Cipher
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv)) // 初始化解密模式
            String(cipher.doFinal(ct), Charsets.UTF_8) // 解密并按 UTF-8 转字符串
        } catch (e: Exception) {
            null // 认证失败/非法 Base64：交给调用方按旧明文处理
        }
    }
}
