package com.friday.assistant.settings

import com.friday.assistant.core.crypto.SecretCipher
import com.friday.assistant.core.logging.SafeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Persists provider API keys encrypted as a single AES-256-GCM blob in noBackupFilesDir.
 * Keys are never written in plaintext, never logged, and excluded from backup & device transfer.
 */
class EncryptedKeyVault(
    private val vaultFile: File,
    private val cipher: SecretCipher,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val mutex = Mutex()

    suspend fun putKey(providerId: String, apiKey: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val map = readMapLocked().toMutableMap()
            val clean = apiKey.trim()
            if (clean.isEmpty()) {
                map.remove(providerId)
            } else {
                map[providerId] = clean
            }
            writeMapLocked(map)
        }
    }

    suspend fun getKey(providerId: String): String? = mutex.withLock {
        withContext(Dispatchers.IO) {
            readMapLocked()[providerId]
        }
    }

    suspend fun getAllKeysSnapshot(): Map<String, String> = mutex.withLock {
        withContext(Dispatchers.IO) {
            readMapLocked()
        }
    }

    suspend fun removeKey(providerId: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val map = readMapLocked().toMutableMap()
            if (map.remove(providerId) != null) {
                writeMapLocked(map)
            }
        }
    }

    suspend fun clearAll() = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (vaultFile.exists()) {
                vaultFile.delete()
            }
        }
    }

    private fun readMapLocked(): Map<String, String> {
        if (!vaultFile.exists() || vaultFile.length() == 0L) return emptyMap()
        return try {
            val encryptedBytes = vaultFile.readBytes()
            val jsonText = cipher.decryptString(encryptedBytes)
            json.decodeFromString<Map<String, String>>(jsonText)
        } catch (e: Exception) {
            SafeLog.e(TAG, "Failed to decrypt key vault", e)
            emptyMap()
        }
    }

    private fun writeMapLocked(map: Map<String, String>) {
        vaultFile.parentFile?.mkdirs()
        val encoded = json.encodeToString(map)
        val encryptedBytes = cipher.encryptString(encoded)
        val tempFile = File(vaultFile.parentFile, "${vaultFile.name}.tmp")
        tempFile.writeBytes(encryptedBytes)
        if (!tempFile.renameTo(vaultFile)) {
            vaultFile.writeBytes(encryptedBytes)
            tempFile.delete()
        }
    }

    companion object {
        private const val TAG = "EncryptedKeyVault"
    }
}
