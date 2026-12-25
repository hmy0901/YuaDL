package com.hmy0901.yuadl.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.network.CookieProvider
import com.hmy0901.yuadl.core.network.UpdateAuthProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local-only AES-256-GCM secret vault protected by Android Keystore hardware-backed keys.
 * Stores user platform cookies (Douyin/Weibo) and optional minimal read-only GitHub PAT
 * strictly on device. Never logs or transmits plaintext credentials outside user-authorized requests.
 */
class AndroidKeystoreVault(context: Context) : CookieProvider, UpdateAuthProvider {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override suspend fun getCookieHeader(platform: Platform): String? = withContext(Dispatchers.IO) {
        decryptKey(cookieKey(platform))
    }

    override suspend fun saveCookieHeader(platform: Platform, cookieHeader: String) = withContext(Dispatchers.IO) {
        if (cookieHeader.isBlank()) {
            prefs.edit().remove(cookieKey(platform)).apply()
        } else {
            encryptAndStore(cookieKey(platform), cookieHeader.trim())
        }
    }

    override suspend fun clearCookies(platform: Platform) = withContext(Dispatchers.IO) {
        prefs.edit().remove(cookieKey(platform)).apply()
    }

    override suspend fun hasCookies(platform: Platform): Boolean = withContext(Dispatchers.IO) {
        !prefs.getString(cookieKey(platform), null).isNullOrBlank()
    }

    override suspend fun getReadOnlyToken(): String? = withContext(Dispatchers.IO) {
        decryptKey(KEY_GITHUB_PAT)
    }

    override suspend fun saveReadOnlyToken(token: String) = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            prefs.edit().remove(KEY_GITHUB_PAT).apply()
        } else {
            encryptAndStore(KEY_GITHUB_PAT, token.trim())
        }
    }

    override suspend fun clearToken() = withContext(Dispatchers.IO) {
        prefs.edit().remove(KEY_GITHUB_PAT).apply()
    }

    override suspend fun hasToken(): Boolean = withContext(Dispatchers.IO) {
        !prefs.getString(KEY_GITHUB_PAT, null).isNullOrBlank()
    }

    suspend fun clearAllSecrets() = withContext(Dispatchers.IO) {
        prefs.edit().clear().apply()
    }

    private fun cookieKey(platform: Platform): String = "enc_cookie_${platform.name.lowercase()}"

    private fun encryptAndStore(prefKey: String, plaintext: String) {
        val secretKey = getOrCreateMasterKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv // 12 bytes for AES-GCM
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        val encoded = Base64.encodeToString(combined, Base64.NO_WRAP)
        prefs.edit().putString(prefKey, encoded).apply()
    }

    private fun decryptKey(prefKey: String): String? {
        val encoded = prefs.getString(prefKey, null) ?: return null
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 16) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen < 12 || combined.size <= 1 + ivLen) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(MASTER_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "yuadl_master_aes_gcm_v1"
        private const val PREFS_NAME = "yuadl_secure_vault"
        private const val KEY_GITHUB_PAT = "enc_github_readonly_pat"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
