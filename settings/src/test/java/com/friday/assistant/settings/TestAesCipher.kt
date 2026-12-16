package com.friday.assistant.settings

import com.friday.assistant.core.crypto.SecretCipher
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class TestAesCipher : SecretCipher {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply {
        init(256, SecureRandom())
    }.generateKey()

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val out = cipher.doFinal(plaintext)
        return byteArrayOf(iv.size.toByte()) + iv + out
    }

    override fun decrypt(ciphertextWithIv: ByteArray): ByteArray {
        val ivLen = ciphertextWithIv[0].toInt() and 0xFF
        val iv = ciphertextWithIv.copyOfRange(1, 1 + ivLen)
        val ct = ciphertextWithIv.copyOfRange(1 + ivLen, ciphertextWithIv.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }
}
