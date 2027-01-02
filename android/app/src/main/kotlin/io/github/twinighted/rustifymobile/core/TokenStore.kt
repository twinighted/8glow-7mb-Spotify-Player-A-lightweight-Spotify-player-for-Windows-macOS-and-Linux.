package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores Spotify tokens in app-private storage, encrypted with an AES-GCM key
 * that never leaves the Android Keystore. Tokens stay on this phone.
 */
class TokenStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rustify_tokens", Context.MODE_PRIVATE)

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun getOrCreateKey(): SecretKey {
        val ks = keyStore()
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    /** Encrypts and stores the tokens. On a broken keystore key it resets the key and retries once. */
    @Synchronized
    fun save(tokens: SavedTokens): Boolean {
        if (encryptAndStore(tokens)) {
            SpyLogger.event("TOKEN", "save ok expiresInMs=${(tokens.expiresAtMs - System.currentTimeMillis()).coerceAtLeast(0L)}")
            return true
        }
        runCatching { keyStore().deleteEntry(ALIAS) }
        prefs.edit().remove(KEY_BLOB).commit()
        val ok = encryptAndStore(tokens)
        SpyLogger.warn("TOKEN", "save first_failed key_reset retry_ok=$ok")
        return ok
    }

    private fun encryptAndStore(tokens: SavedTokens): Boolean = runCatching {
        val plain = "${tokens.access}\n${tokens.refresh}\n${tokens.expiresAtMs}".toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val cipherText = cipher.doFinal(plain)
        val blob = Base64.encodeToString(cipher.iv + cipherText, Base64.NO_WRAP)
        prefs.edit().putString(KEY_BLOB, blob).commit()
    }.getOrDefault(false)

    private fun decryptStored(): SavedTokens? {
        val blob = prefs.getString(KEY_BLOB, null) ?: return null
        val bytes = Base64.decode(blob, Base64.NO_WRAP)
        if (bytes.size < 13) return null
        val iv = bytes.copyOfRange(0, 12)
        val body = bytes.copyOfRange(12, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val parts = String(cipher.doFinal(body), Charsets.UTF_8).split("\n")
        if (parts.size != 3) return null
        val access = parts[0]
        val refresh = parts[1]
        val expires = parts[2].toLongOrNull() ?: 0L
        if (access.isEmpty() && refresh.isEmpty()) return null
        return SavedTokens(access, refresh, expires)
    }

    @Synchronized
    fun load(): SavedTokens? = try {
        decryptStored().also { SpyLogger.event("TOKEN", "load found=${it != null} expired=${it != null && it.expiresAtMs <= System.currentTimeMillis()}") }
    } catch (t: Throwable) {
        // Unreadable blob (for example after a keystore reset): drop it and treat as signed out.
        SpyLogger.warn("TOKEN", "load failed type=${t.javaClass.name} blob_removed=1")
        prefs.edit().remove(KEY_BLOB).commit()
        null
    }

    @Synchronized
    fun clear() {
        prefs.edit().clear().commit()
        runCatching { keyStore().deleteEntry(ALIAS) }
        SpyLogger.event("TOKEN", "clear done")
    }

    companion object {
        private const val ALIAS = "rustify_mobile_tokens"
        private const val KEY_BLOB = "tokens"
    }
}
