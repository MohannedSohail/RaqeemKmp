package org.mohtech.app.data.storage

/**
 * Field-level encryption abstraction used by [SqlDelightExpenseStorage]
 * to protect sensitive textual and JSON columns at rest.
 */
interface FieldCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String
}

/**
 * Pass-through cipher for platforms where full-database or OS-level
 * volume/file protection handles encryption at rest (Android SQLCipher, iOS NSFileProtectionComplete).
 */
object NoOpFieldCipher : FieldCipher {
    override fun encrypt(plaintext: String): String = plaintext
    override fun decrypt(ciphertext: String): String = ciphertext
}
