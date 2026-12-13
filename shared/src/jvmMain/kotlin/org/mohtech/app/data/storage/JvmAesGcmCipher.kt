package org.mohtech.app.data.storage

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * JVM/Desktop AES-256-GCM field cipher.
 * Uses a 12-byte SecureRandom IV and 128-bit authentication tag, encoding outputs
 * as `"v1:" + Base64(iv + ciphertext)`. Fails closed on any non-`"v1:"` payload,
 * tampered ciphertext/tag, or wrong key.
 */
class JvmAesGcmFieldCipher(
    private val keyFile: File
) : FieldCipher {

    private val secureRandom = SecureRandom()
    private val keyLock = Any()

    @Volatile
    private var cachedKey: SecretKey? = null

    override fun encrypt(plaintext: String): String {
        val secretKey = getOrCreateSecretKey()
        val iv = ByteArray(IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))

        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)

        return VERSION_PREFIX + Base64.getEncoder().encodeToString(combined)
    }

    override fun decrypt(ciphertext: String): String {
        require(ciphertext.startsWith(VERSION_PREFIX)) {
            "Unsupported or unencrypted ciphertext format: expected '$VERSION_PREFIX' prefix"
        }
        val encoded = ciphertext.substring(VERSION_PREFIX.length)
        val combined = Base64.getDecoder().decode(encoded)
        require(combined.size >= IV_LENGTH_BYTES + GCM_TAG_BYTES) {
            "Malformed AES-GCM payload: insufficient length (${combined.size} bytes)"
        }

        val iv = combined.copyOfRange(0, IV_LENGTH_BYTES)
        val encrypted = combined.copyOfRange(IV_LENGTH_BYTES, combined.size)

        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainBytes = cipher.doFinal(encrypted)
        return String(plainBytes, Charsets.UTF_8)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(keyLock) {
            cachedKey?.let { return it }
            val loaded = if (keyFile.exists()) {
                val raw = keyFile.readBytes()
                require(raw.size == KEY_LENGTH_BYTES) {
                    "Invalid master key length in ${keyFile.name}: expected $KEY_LENGTH_BYTES bytes, found ${raw.size}"
                }
                SecretKeySpec(raw, "AES")
            } else {
                keyFile.parentFile?.mkdirs()
                val raw = ByteArray(KEY_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
                writeKeyAtomically(raw)
                SecretKeySpec(raw, "AES")
            }
            cachedKey = loaded
            loaded
        }
    }

    private fun writeKeyAtomically(keyBytes: ByteArray) {
        val parent = keyFile.parentFile ?: File(".")
        val tempFile = File(parent, "${keyFile.name}.tmp")
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(keyBytes)
                fos.flush()
                fos.fd.sync()
            }
            applyOwnerOnlyPermissions(tempFile)
            try {
                Files.move(
                    tempFile.toPath(),
                    keyFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    keyFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            applyOwnerOnlyPermissions(keyFile)
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    private fun applyOwnerOnlyPermissions(file: File) {
        runCatching {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val VERSION_PREFIX = "v1:"
        private const val IV_LENGTH_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = 16
        private const val KEY_LENGTH_BYTES = 32
    }
}
