package com.nexo.binance.core.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import java.util.Collections
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore (AES-256-GCM) credential vault for API keys & Telegram tokens.
 * Never logs or exposes raw plaintext outside explicit caller invocation.
 */
class SecureCredentialVault(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    private val failedDecryptionKeys = Collections.synchronizedSet(mutableSetOf<String>())

    fun hasDecryptionFailure(): Boolean = failedDecryptionKeys.isNotEmpty()
    fun decryptionFailedKeys(): Set<String> = synchronized(failedDecryptionKeys) { failedDecryptionKeys.toSet() }

    private fun getOrCreateKey(): SecretKey {
        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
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

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(name: String, encoded: String): String? = runCatching {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        if (combined.size <= IV_BYTES) return null
        val iv = combined.copyOfRange(0, IV_BYTES)
        val ciphertext = combined.copyOfRange(IV_BYTES, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val plain = String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        failedDecryptionKeys.remove(name)
        plain
    }.onFailure { exc ->
        failedDecryptionKeys.add(name)
        Log.e("SecureCredentialVault", "Keystore decryption failed for '$name' (${exc.javaClass.simpleName}) — user must re-enter secret")
    }.getOrNull()

    fun saveSecret(name: String, value: String) {
        failedDecryptionKeys.remove(name)
        if (value.isBlank()) {
            prefs.edit { remove(name) }
        } else {
            prefs.edit { putString(name, encrypt(value.trim())) }
        }
    }

    fun getSecret(name: String): String =
        prefs.getString(name, null)?.let { decrypt(name, it) }.orEmpty()

    fun hasSecret(name: String): Boolean = !prefs.getString(name, null).isNullOrBlank()

    var binanceApiKey: String
        get() = getSecret(KEY_BINANCE_API)
        set(value) = saveSecret(KEY_BINANCE_API, value)

    var binanceApiSecret: String
        get() = getSecret(KEY_BINANCE_SECRET)
        set(value) = saveSecret(KEY_BINANCE_SECRET, value)

    var telegramToken: String
        get() = getSecret(KEY_TG_TOKEN)
        set(value) = saveSecret(KEY_TG_TOKEN, value)

    var telegramChatId: String
        get() = getSecret(KEY_TG_CHAT)
        set(value) = saveSecret(KEY_TG_CHAT, value)

    var geminiApiKey: String
        get() = getSecret(KEY_GEMINI_API)
        set(value) = saveSecret(KEY_GEMINI_API, value)

    var fallbackApiKey: String
        get() = getSecret(KEY_FALLBACK_AI_API)
        set(value) = saveSecret(KEY_FALLBACK_AI_API, value)

    var webhookToken: String
        get() = getSecret(KEY_WEBHOOK_TOKEN)
        set(value) = saveSecret(KEY_WEBHOOK_TOKEN, value)

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "botft_master_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val PREFS_NAME = "botft_secure_vault"

        const val KEY_BINANCE_API = "binance_api_key"
        const val KEY_BINANCE_SECRET = "binance_api_secret"
        const val KEY_TG_TOKEN = "telegram_bot_token"
        const val KEY_TG_CHAT = "telegram_chat_id"
        const val KEY_GEMINI_API = "gemini_api_key"
        const val KEY_FALLBACK_AI_API = "fallback_ai_api_key"
        const val KEY_WEBHOOK_TOKEN = "webhook_secret_token"
    }
}
