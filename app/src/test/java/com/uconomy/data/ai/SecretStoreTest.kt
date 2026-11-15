package com.uconomy.data.ai

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [SecretStore] 的存取逻辑。
 *
 * 用可逆的假 [KeyCipher]（Base64）代替 Keystore：`AndroidKeyStore` 在 Robolectric 里
 * 没有完整实现，而这里要验证的是「存取/掩码/清除/空白处理」，不是系统密钥库本身。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecretStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** 明文前缀标记：用来断言存储层没有直接落明文。 */
    private class FakeCipher : KeyCipher {
        override fun encrypt(plain: String): String =
            Base64.encodeToString(plain.toByteArray(), Base64.NO_WRAP)

        override fun decrypt(payload: String): String =
            String(Base64.decode(payload, Base64.NO_WRAP))
    }

    private fun newStore() = SecretStore(context, FakeCipher())

    private fun rawPrefs() =
        context.getSharedPreferences(AiSettings.FILE_NAME, Context.MODE_PRIVATE)

    @Before
    fun clearPrefs() {
        rawPrefs().edit().clear().commit()
    }

    @Test
    fun `保存后能原样读回`() {
        val store = newStore()
        store.save("sk-abcdefghijklmn")

        assertEquals("sk-abcdefghijklmn", store.load())
        assertTrue(store.hasKey())
    }

    @Test
    fun `落盘的是密文，不是明文`() {
        newStore().save("sk-super-secret-value")

        val stored = rawPrefs().all.values.filterIsInstance<String>().joinToString("|")
        assertFalse("存储里不应出现明文 Key", "sk-super-secret-value" in stored)
    }

    @Test
    fun `保存空白等价于清除`() {
        val store = newStore()
        store.save("sk-abcdefghijklmn")
        store.save("   ")

        assertNull(store.load())
        assertFalse(store.hasKey())
    }

    @Test
    fun `掩码只露出前三位与后四位`() {
        val store = newStore()
        store.save("sk-abcdefghijklmn")

        assertEquals("sk-****klmn", store.masked())
    }

    @Test
    fun `过短的 Key 整体隐藏`() {
        val store = newStore()
        store.save("short")

        assertEquals("****", store.masked())
    }

    @Test
    fun `清除后既读不到也没有掩码`() {
        val store = newStore()
        store.save("sk-abcdefghijklmn")
        store.clear()

        assertNull(store.load())
        assertNull(store.masked())
        assertFalse(store.hasKey())
    }

    @Test
    fun `解不开的密文按未配置处理`() {
        rawPrefs().edit().putString("api_key_ciphertext", "!!!not-base64!!!").commit()

        val store = newStore()
        // Base64 解码失败会被 runCatching 吞掉，返回 null 而不是崩溃。
        assertNull(store.load())
        // hasKey 只看有没有密文，调用方仍应以 load() 是否为空为准。
        assertTrue(store.hasKey())
    }
}
