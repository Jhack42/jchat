package com.example.jchat.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.MessageDigest
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureTokenStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("jchat_auth", Context.MODE_PRIVATE)

    fun readToken(serverUrl: String): String? {
        val encoded = preferences.getString(tokenKey(serverUrl), null) ?: return null
        return decryptToken(encoded, tokenKey(serverUrl))
    }

    fun migrateLegacyToken(serverUrl: String, legacyServerUrl: String?) {
        if (legacyServerUrl.isNullOrBlank() ||
            runCatching { ServerConfigStore.normalizeServerUrl(serverUrl) }
                .getOrNull() != runCatching { ServerConfigStore.normalizeServerUrl(legacyServerUrl) }
                .getOrNull()
        ) return
        val legacy = preferences.getString(LEGACY_TOKEN_KEY, null) ?: return
        val key = tokenKey(serverUrl)
        if (preferences.contains(key)) return
        val token = decryptToken(legacy, LEGACY_TOKEN_KEY) ?: return
        writeToken(serverUrl, token)
        preferences.edit().remove(LEGACY_TOKEN_KEY).apply()
    }

    private fun decryptToken(encoded: String, storageKey: String): String? {
        return try {
            val stored = Base64.decode(encoded, Base64.NO_WRAP)
            val iv = stored.copyOfRange(0, IV_LENGTH)
            val ciphertext = stored.copyOfRange(IV_LENGTH, stored.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
            if (storageKey != LEGACY_TOKEN_KEY) {
                cipher.updateAAD(storageKey.toByteArray(Charsets.UTF_8))
            }
            cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
        } catch (_: Exception) {
            preferences.edit().remove(storageKey).apply()
            null
        }
    }

    fun writeToken(serverUrl: String, token: String) {
        val key = tokenKey(serverUrl)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        preferences.edit().putString(key, Base64.encodeToString(encrypted, Base64.NO_WRAP)).apply()
    }

    fun clear(serverUrl: String) {
        preferences.edit().remove(tokenKey(serverUrl)).apply()
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val TOKEN_PREFIX = "encrypted_access_token_"
        const val LEGACY_TOKEN_KEY = "encrypted_access_token"
        const val KEY_ALIAS = "jchat_mobile_session"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
        const val TAG_LENGTH_BITS = 128
    }

    private fun tokenKey(serverUrl: String): String {
        val normalized = ServerConfigStore.normalizeServerUrl(serverUrl)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
        return TOKEN_PREFIX + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
