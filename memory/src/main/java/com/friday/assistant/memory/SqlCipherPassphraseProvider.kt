package com.friday.assistant.memory

import android.content.Context
import com.friday.assistant.core.crypto.SecretCipher
import java.io.File
import java.security.SecureRandom

/**
 * Generates and persists a 256-bit SQLCipher database passphrase wrapped by Android Keystore.
 * Note: The returned ByteArray is retained by SupportOpenHelperFactory for lazy DB open,
 * so callers must not zero it out immediately after Room.databaseBuilder(...).build().
 */
class SqlCipherPassphraseProvider(
    private val keyFile: File,
    private val cipher: SecretCipher
) {
    @Synchronized
    fun getOrCreatePassphrase(): ByteArray {
        if (keyFile.exists() && keyFile.length() > 0L) {
            return cipher.decrypt(keyFile.readBytes())
        }
        val passphrase = ByteArray(32).apply {
            SecureRandom().nextBytes(this)
        }
        keyFile.parentFile?.mkdirs()
        val wrapped = cipher.encrypt(passphrase)
        val tmp = File(keyFile.parentFile, "${keyFile.name}.tmp")
        tmp.writeBytes(wrapped)
        if (!tmp.renameTo(keyFile)) {
            keyFile.writeBytes(wrapped)
            tmp.delete()
        }
        return passphrase
    }

    companion object {
        fun defaultKeyFile(context: Context): File =
            File(context.noBackupFilesDir, "friday_vault/db_key.enc")
    }
}
