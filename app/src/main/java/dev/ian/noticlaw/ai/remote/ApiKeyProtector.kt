package dev.ian.noticlaw.ai.remote

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import timber.log.Timber
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Protects the user-supplied remote API key at rest. [reveal] must be callable
 * without user interaction because notification analysis runs in the background,
 * so the Keystore key is intentionally not bound to biometric authentication.
 */
interface ApiKeyProtector {
    /** Encrypts [plainText] into a self-contained storable blob. */
    fun protect(plainText: String): String

    /**
     * Decrypts a blob produced by [protect], or returns null when the blob or the
     * backing key is no longer readable (e.g. restored from a backup on another
     * device, lock screen removed). Callers should treat null as "no key stored".
     */
    fun reveal(blob: String): String?
}

/**
 * AES/GCM encryption with a non-exportable key held in the Android Keystore.
 * On devices with a TEE or StrongBox the key material never leaves secure
 * hardware; only ciphertext is ever persisted.
 */
class KeystoreApiKeyProtector : ApiKeyProtector {
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    override fun protect(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        initCipher(cipher, Cipher.ENCRYPT_MODE)
        val ciphertext = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + ciphertext, Base64.NO_WRAP)
    }

    override fun reveal(blob: String): String? {
        val bytes = try {
            Base64.decode(blob, Base64.NO_WRAP)
        } catch (failure: IllegalArgumentException) {
            Timber.w("event=api_key_decrypt_failed reason=malformed_blob")
            return null
        }
        if (bytes.size <= GCM_IV_LENGTH_BYTES) {
            Timber.w("event=api_key_decrypt_failed reason=truncated_blob")
            return null
        }
        val iv = bytes.copyOfRange(0, GCM_IV_LENGTH_BYTES)
        val ciphertext = bytes.copyOfRange(GCM_IV_LENGTH_BYTES, bytes.size)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            )
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (failure: GeneralSecurityException) {
            Timber.w(failure, "event=api_key_decrypt_failed")
            null
        }
    }

    private fun initCipher(cipher: Cipher, mode: Int) {
        try {
            cipher.init(mode, secretKey())
        } catch (invalidated: GeneralSecurityException) {
            // Lock screen removal or a factory reset can permanently invalidate
            // the key; drop it and regenerate so new keys can still be stored.
            Timber.w(invalidated, "event=api_key_keystore_key_invalidated")
            keyStore.deleteEntry(KEY_ALIAS)
            cipher.init(mode, secretKey())
        }
    }

    private fun secretKey(): SecretKey {
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "noticlaw_remote_api_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_SIZE_BITS = 256
        const val GCM_IV_LENGTH_BYTES = 12
        const val GCM_TAG_LENGTH_BITS = 128
    }
}
