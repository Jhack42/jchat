package com.example.jchat.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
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

    fun readToken(account: SavedAccount): String? {
        val key = accountTokenKey(account.id)
        val encoded = preferences.getString(key, null) ?: return null
        return decryptToken(encoded, key)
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

    fun migrateServer(fromServerUrl: String, toServerUrl: String): Map<String, String> {
        val from = ServerConfigStore.normalizeServerUrl(fromServerUrl)
        val to = ServerConfigStore.normalizeServerUrl(toServerUrl)
        if (from == to) return emptyMap()

        val migrations = mutableMapOf<String, String>()
        val existingByUserId = accounts(to).associateBy { it.userId }

        for (oldAccount in accounts(from)) {
            val token = readToken(oldAccount) ?: continue
            val existing = existingByUserId[oldAccount.userId]
            val newAccount = if (existing != null) {
                if (readToken(existing).isNullOrBlank()) {
                    writeToken(existing, token)
                }
                existing
            } else {
                saveAccount(
                    to,
                    AccountProfile(
                        oldAccount.userId,
                        oldAccount.email,
                        oldAccount.username,
                        oldAccount.firstName,
                        oldAccount.lastName,
                        oldAccount.picture
                    ),
                    token
                )
            }
            migrations[oldAccount.id] = newAccount.id
            removeAccount(oldAccount)
        }

        val legacyToken = readToken(from)
        if (!legacyToken.isNullOrBlank() && readToken(to).isNullOrBlank()) {
            writeToken(to, legacyToken)
        }
        clear(from)
        return migrations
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
        writeEncryptedToken(key, token)
    }

    fun writeToken(account: SavedAccount, token: String) {
        require(token.isNotBlank()) { "El token de sesión no puede estar vacío." }
        writeEncryptedToken(accountTokenKey(account.id), token)
    }

    fun clearToken(account: SavedAccount) {
        preferences.edit().remove(accountTokenKey(account.id)).apply()
    }

    fun saveAccount(serverUrl: String, profile: AccountProfile, token: String): SavedAccount {
        val normalizedServer = ServerConfigStore.normalizeServerUrl(serverUrl)
        val id = accountId(normalizedServer, profile.userId)
        val account = SavedAccount(
            id = id,
            serverUrl = normalizedServer,
            userId = profile.userId,
            email = profile.email,
            username = profile.username,
            firstName = profile.firstName,
            lastName = profile.lastName,
            picture = profile.picture
        )
        val accountKeys = preferences.getStringSet(ACCOUNT_KEYS, emptySet())
            .orEmpty()
            .toMutableSet()
            .apply { add(id) }
        val encryptedToken = encryptToken(accountTokenKey(id), token)
        preferences.edit()
            .putString(accountRecordKey(id), encodeAccount(account))
            .putStringSet(ACCOUNT_KEYS, accountKeys)
            .putString(activeAccountKey(normalizedServer), id)
            .putString(accountTokenKey(id), encryptedToken)
            .remove(tokenKey(normalizedServer))
            .apply()
        return account
    }

    fun updateAccountProfile(serverUrl: String, profile: AccountProfile): SavedAccount? {
        val normalizedServer = ServerConfigStore.normalizeServerUrl(serverUrl)
        val id = accountId(normalizedServer, profile.userId)
        val key = accountRecordKey(id)
        if (!preferences.contains(key)) return null
        val account = SavedAccount(
            id = id,
            serverUrl = normalizedServer,
            userId = profile.userId,
            email = profile.email,
            username = profile.username,
            firstName = profile.firstName,
            lastName = profile.lastName,
            picture = profile.picture
        )
        preferences.edit().putString(key, encodeAccount(account)).apply()
        return account
    }

    fun accounts(serverUrl: String): List<SavedAccount> {
        val normalizedServer = ServerConfigStore.normalizeServerUrl(serverUrl)
        return preferences.getStringSet(ACCOUNT_KEYS, emptySet())
            .orEmpty()
            .mapNotNull { id ->
                preferences.getString(accountRecordKey(id), null)?.let(::decodeAccount)
            }
            .filter { it.serverUrl == normalizedServer }
            .sortedBy { it.displayName.lowercase() }
    }

    fun activeAccount(serverUrl: String): SavedAccount? {
        val normalizedServer = ServerConfigStore.normalizeServerUrl(serverUrl)
        val available = accounts(normalizedServer)
        val selectedId = preferences.getString(activeAccountKey(normalizedServer), null)
        val selected = available.firstOrNull { it.id == selectedId }
        if (selected != null && !readToken(selected).isNullOrBlank()) return selected
        val fallback = available.firstOrNull { !readToken(it).isNullOrBlank() }
            ?: available.firstOrNull()
        return fallback?.also { selectAccount(normalizedServer, it.id) }
    }

    fun selectAccount(serverUrl: String, accountId: String) {
        val normalizedServer = ServerConfigStore.normalizeServerUrl(serverUrl)
        require(accounts(normalizedServer).any { it.id == accountId }) {
            "La cuenta ya no está guardada en este servidor."
        }
        preferences.edit().putString(activeAccountKey(normalizedServer), accountId).apply()
    }

    fun removeAccount(account: SavedAccount) {
        val accountKeys = preferences.getStringSet(ACCOUNT_KEYS, emptySet())
            .orEmpty()
            .toMutableSet()
            .apply { remove(account.id) }
        val editor = preferences.edit()
            .remove(accountRecordKey(account.id))
            .remove(accountTokenKey(account.id))
            .remove(tokenKey(account.serverUrl))
            .putStringSet(ACCOUNT_KEYS, accountKeys)
        val activeKey = activeAccountKey(account.serverUrl)
        if (preferences.getString(activeKey, null) == account.id) {
            editor.remove(activeKey)
        }
        editor.apply()
    }

    private fun writeEncryptedToken(key: String, token: String) {
        preferences.edit().putString(key, encryptToken(key, token)).apply()
    }

    private fun encryptToken(key: String, token: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(key.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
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
        const val ACCOUNT_TOKEN_PREFIX = "encrypted_account_token_"
        const val ACCOUNT_RECORD_PREFIX = "saved_account_"
        const val ACCOUNT_KEYS = "saved_account_keys"
        const val ACTIVE_ACCOUNT_PREFIX = "active_account_"
        const val LEGACY_TOKEN_KEY = "encrypted_access_token"
        const val KEY_ALIAS = "jchat_mobile_session"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
        const val TAG_LENGTH_BITS = 128
    }

    private fun tokenKey(serverUrl: String): String {
        val normalized = ServerConfigStore.normalizeServerUrl(serverUrl)
        return TOKEN_PREFIX + digest(normalized)
    }

    private fun accountId(serverUrl: String, userId: String): String =
        digest("${ServerConfigStore.normalizeServerUrl(serverUrl)}\n$userId")

    private fun accountTokenKey(accountId: String): String = ACCOUNT_TOKEN_PREFIX + accountId

    private fun accountRecordKey(accountId: String): String = ACCOUNT_RECORD_PREFIX + accountId

    private fun activeAccountKey(serverUrl: String): String =
        ACTIVE_ACCOUNT_PREFIX + digest(ServerConfigStore.normalizeServerUrl(serverUrl))

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun encodeAccount(account: SavedAccount): String = JSONObject()
        .put("id", account.id)
        .put("serverUrl", account.serverUrl)
        .put("userId", account.userId)
        .put("email", account.email)
        .put("username", account.username)
        .put("firstName", account.firstName)
        .put("lastName", account.lastName)
        .put("picture", account.picture)
        .toString()

    private fun decodeAccount(encoded: String): SavedAccount {
        val json = JSONObject(encoded)
        return SavedAccount(
            id = json.getString("id"),
            serverUrl = ServerConfigStore.normalizeServerUrl(json.getString("serverUrl")),
            userId = json.getString("userId"),
            email = json.optString("email"),
            username = json.optString("username"),
            firstName = json.optString("firstName"),
            lastName = json.optString("lastName"),
            picture = json.optString("picture").takeIf {
                it.isNotBlank() && it != "null"
            }
        )
    }
}
