package com.example.jchat.mlspoc.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object DatabaseKey {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val PREFERENCES = "jchat_mls_poc_db_key"
    private const val TAG_LENGTH_BITS = 128

    fun get(context: Context, databaseName: String): ByteArray {
        val alias = "jchat.mls.poc.$databaseName"
        val key = getOrCreateKeystoreKey(alias)
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val wrappedValue = preferences.getString(databaseName, null)
        if (wrappedValue != null) {
            val wrapped = Base64.decode(wrappedValue, Base64.NO_WRAP)
            require(wrapped.size > 12) { "Stored SQLCipher key envelope is invalid" }
            val iv = wrapped.copyOfRange(0, 12)
            val ciphertext = wrapped.copyOfRange(12, wrapped.size)
            return Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
                doFinal(ciphertext)
            }
        }

        val passphrase = ByteArray(32).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val wrapped = cipher.iv + cipher.doFinal(passphrase)
        check(
            preferences.edit()
                .putString(databaseName, Base64.encodeToString(wrapped, Base64.NO_WRAP))
                .commit(),
        ) { "Could not persist the wrapped SQLCipher database key" }
        return passphrase
    }

    private fun getOrCreateKeystoreKey(alias: String): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) {
            return existing
        }

        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }
}
