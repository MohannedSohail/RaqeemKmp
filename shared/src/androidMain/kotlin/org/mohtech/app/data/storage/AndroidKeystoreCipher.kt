package org.mohtech.app.data.storage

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

/**
 * Generates and wraps/unwraps a 32-byte random SQLCipher database passphrase using
 * Android Keystore (AES/GCM/NoPadding, 256-bit key). The wrapped passphrase is
 * persisted in MODE_PRIVATE SharedPreferences using synchronous commit().
 */
class AndroidKeystoreCipher(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    fun getOrCreateSqlCipherPassphrase(): ByteArray = synchronized(lock) {
        val wrappedIvB64 = prefs.getString(PREF_WRAPPED_IV, null)
        val wrappedCiphertextB64 = prefs.getString(PREF_WRAPPED_CIPHERTEXT, null)

        if (!wrappedIvB64.isNullOrBlank() && !wrappedCiphertextB64.isNullOrBlank()) {
            val iv = Base64.decode(wrappedIvB64, Base64.NO_WRAP)
            val wrappedCiphertext = Base64.decode(wrappedCiphertextB64, Base64.NO_WRAP)
            val secretKey = getOrCreateMasterKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(wrappedCiphertext)
        }

        val passphrase = ByteArray(PASSPHRASE_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
        val secretKey = getOrCreateMasterKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val wrappedCiphertext = cipher.doFinal(passphrase)

        val committed = prefs.edit()
            .putString(PREF_WRAPPED_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString(PREF_WRAPPED_CIPHERTEXT, Base64.encodeToString(wrappedCiphertext, Base64.NO_WRAP))
            .commit()
        check(committed) { "Failed to persist wrapped SQLCipher passphrase to SharedPreferences" }

        return passphrase
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "raqeem_sqlcipher_master_key"
        private const val PREFS_NAME = "raqeem_keystore_prefs"
        private const val PREF_WRAPPED_IV = "sqlcipher_wrapped_iv"
        private const val PREF_WRAPPED_CIPHERTEXT = "sqlcipher_wrapped_ciphertext"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PASSPHRASE_LENGTH_BYTES = 32
    }
}
