package com.mastermind.dashboard.data.secure

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.AppJson
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 凭据存储：Android Keystore AES-256/GCM 加密后放 SharedPreferences。
 * 不使用已废弃的 security-crypto alpha。
 */
class CredentialStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // 进程内缓存：避免每次（尤其是 1 分钟周期）刷新都走 Android Keystore Binder 解密与 JSON 反序列化
    private val memoryCache = java.util.concurrent.ConcurrentHashMap<String, StoredCredentials>()

    @Volatile
    private var cachedKey: SecretKey? = null

    fun put(accountId: String, credentials: StoredCredentials) {
        memoryCache[accountId] = credentials
        val json = AppJson.encodeToString(StoredCredentials.serializer(), credentials)
        val encrypted = encrypt(json)
        if (encrypted != null) {
            prefs.edit().putString(KEY_PREFIX + accountId, encrypted).apply()
        }
    }

    fun get(accountId: String): StoredCredentials {
        memoryCache[accountId]?.let { return it }
        val raw = prefs.getString(KEY_PREFIX + accountId, null) ?: return StoredCredentials().also { memoryCache[accountId] = it }
        val json = decrypt(raw) ?: return StoredCredentials()
        val parsed = runCatching { AppJson.decodeFromString(StoredCredentials.serializer(), json) }.getOrDefault(StoredCredentials())
        memoryCache[accountId] = parsed
        return parsed
    }

    fun remove(accountId: String) {
        memoryCache.remove(accountId)
        prefs.edit().remove(KEY_PREFIX + accountId).apply()
    }

    fun clearAll() {
        memoryCache.clear()
        prefs.edit().clear().apply()
    }

    fun hasCredentials(accountId: String): Boolean = prefs.contains(KEY_PREFIX + accountId)

    /** 仅用于调试断言：确认磁盘上的值不是明文 JSON。 */
    fun rawStoredValue(accountId: String): String? = prefs.getString(KEY_PREFIX + accountId, null)

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let {
            cachedKey = it
            return it
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey().also { cachedKey = it }
    }

    private fun encrypt(plain: String): String? = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    }.getOrNull()

    private fun decrypt(stored: String): String? = runCatching {
        val parts = stored.split(":", limit = 2)
        if (parts.size != 2) return null
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ct = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ct), Charsets.UTF_8)
    }.getOrNull()

    companion object {
        private const val PREFS_NAME = "mastermind_secure_credentials"
        private const val KEY_PREFIX = "cred_"
        private const val KEY_ALIAS = "mastermind_credentials_key_v1"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
