package com.friday.assistant.core.crypto

/**
 * Abstraction over authenticated encryption for secrets stored locally on device.
 */
interface SecretCipher {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ciphertextWithIv: ByteArray): ByteArray

    fun encryptString(plaintext: String): ByteArray =
        encrypt(plaintext.toByteArray(Charsets.UTF_8))

    fun decryptString(ciphertextWithIv: ByteArray): String =
        String(decrypt(ciphertextWithIv), Charsets.UTF_8)
}
