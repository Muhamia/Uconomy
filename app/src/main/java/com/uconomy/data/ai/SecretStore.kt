package com.uconomy.data.ai

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API Key 的加解密抽象。
 *
 * 抽成接口是为了可测：`AndroidKeyStore` 在 Robolectric 里没有完整实现，
 * 单测注入一个内存假实现即可验证「存取/掩码/清除」逻辑，
 * 真正的 Keystore 行为在真机上有系统保证。
 */
interface KeyCipher {
    fun encrypt(plain: String): String
    fun decrypt(payload: String): String
}

/**
 * 用 Android Keystore 的 AES-256-GCM 加密。
 *
 * 密钥本身不可导出（`KeyGenParameterSpec` 默认如此），即使拿到 SharedPreferences 文件，
 * 换一台设备或换了应用签名也无法解出明文。
 */
class KeystoreCipher : KeyCipher {

    override fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))

        // 载荷结构：[iv 长度 1 字节][iv][密文]。GCM 的 iv 长度随实现变化，不能写死 12。
        val payload = ByteArray(1 + iv.size + encrypted.size)
        payload[0] = iv.size.toByte()
        System.arraycopy(iv, 0, payload, 1, iv.size)
        System.arraycopy(encrypted, 0, payload, 1 + iv.size, encrypted.size)
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    override fun decrypt(payload: String): String {
        val bytes = Base64.decode(payload, Base64.NO_WRAP)
        require(bytes.isNotEmpty()) { "密文为空" }
        val ivSize = bytes[0].toInt() and 0xFF
        require(bytes.size > 1 + ivSize) { "密文长度不合法" }
        val iv = bytes.copyOfRange(1, 1 + ivSize)
        val encrypted = bytes.copyOfRange(1 + ivSize, bytes.size)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "uconomy_ai_api_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/**
 * API Key 的存取。
 *
 * 只暴露「保存 / 读取 / 是否存在 / 掩码 / 清除」，不提供任何把明文写进日志的入口。
 * 与 [AiSettings] 共用同一个 prefs 文件，备份规则只需排除一处。
 */
class SecretStore(
    context: Context,
    private val cipher: KeyCipher = KeystoreCipher(),
) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(AiSettings.FILE_NAME, Context.MODE_PRIVATE)

    /** 传空串等价于清除，避免界面把空值当成有效 Key 保存下来。 */
    fun save(apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            clear()
            return
        }
        prefs.edit().putString(KEY_CIPHERTEXT, cipher.encrypt(trimmed)).apply()
    }

    /** 解不出时返回 null（例如换机后 Keystore 密钥已不存在），调用方按「未配置」处理。 */
    fun load(): String? {
        val payload = prefs.getString(KEY_CIPHERTEXT, null) ?: return null
        return runCatching { cipher.decrypt(payload) }.getOrNull()
    }

    fun hasKey(): Boolean = !prefs.getString(KEY_CIPHERTEXT, null).isNullOrBlank()

    fun clear() {
        prefs.edit().remove(KEY_CIPHERTEXT).apply()
    }

    /** 界面展示用：`sk-****abcd`。绝不返回完整 Key。 */
    fun masked(): String? {
        val key = load() ?: return null
        if (key.length <= MIN_MASKABLE_LENGTH) return MASK
        return key.take(MASK_PREFIX) + MASK + key.takeLast(MASK_SUFFIX)
    }

    private companion object {
        const val KEY_CIPHERTEXT = "api_key_ciphertext"
        const val MASK = "****"
        const val MASK_PREFIX = 3
        const val MASK_SUFFIX = 4
        const val MIN_MASKABLE_LENGTH = 8
    }
}
