package com.friday.assistant.core.companion

import kotlinx.serialization.Serializable
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.LinkedHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Serializable
enum class CompanionCapability(
    val requiresConfirmation: Boolean,
    val description: String
) {
    STATUS(false, "Read companion PC health, CPU, RAM, battery, and active window"),
    FILE_LIST(false, "List files inside the companion sandbox folder"),
    FILE_DOWNLOAD(false, "Download a file from the companion sandbox folder with SHA-256 verification"),
    SCREENSHOT(true, "Capture a single user-authorized screenshot of the companion PC"),
    OPEN_APP(true, "Launch an allowlisted desktop application"),
    FILE_UPLOAD(true, "Upload a file to the companion sandbox folder with SHA-256 verification"),
    WAKE_ON_LAN(true, "Send a Wake-on-LAN magic packet to the paired PC"),
    LOCK_SCREEN(true, "Lock the companion PC desktop session"),
    RUN_PROJECT_TASK(true, "Run a pre-registered named project task (no arbitrary shell)"),
    SHUTDOWN(true, "Shut down the companion PC after explicit confirmation")
}

@Serializable
data class CompanionPairingBundle(
    val deviceId: String,
    val deviceName: String,
    val endpointUrl: String,
    val certSha256Hex: String,
    val sharedSecretBase64: String,
    val allowedCapabilities: Set<CompanionCapability> = CompanionCapability.entries.toSet(),
    val issuedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val macAddress: String? = null
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtEpochMs

    fun validate(allowLoopbackCleartext: Boolean = false): String? {
        if (deviceId.isBlank() || deviceId.length > 64) return "Invalid deviceId."
        if (deviceName.isBlank() || deviceName.length > 80) return "Invalid deviceName."
        val urlError = CompanionSecurity.validateEndpointUrl(endpointUrl, allowLoopbackCleartext)
        if (urlError != null) return urlError
        val secretBytes = runCatching { Base64.getDecoder().decode(sharedSecretBase64) }.getOrNull()
            ?: return "Invalid sharedSecretBase64."
        if (secretBytes.size < 32) return "Shared secret must be at least 256 bits (32 bytes)."
        if (!allowLoopbackCleartext && !certSha256Hex.matches(Regex("^[0-9a-fA-F]{64}$"))) {
            return "TLS certificate SHA-256 pin must be 64 hex characters."
        }
        if (expiresAtEpochMs <= issuedAtEpochMs) return "expiresAtEpochMs must be after issuedAtEpochMs."
        if (macAddress != null && !CompanionSecurity.isValidMacAddress(macAddress)) {
            return "Invalid Wake-on-LAN MAC address."
        }
        return null
    }
}

@Serializable
data class CompanionRequestEnvelope(
    val requestId: String,
    val deviceId: String,
    val capability: CompanionCapability,
    val argumentsJson: String = "{}",
    val timestampEpochMs: Long,
    val nonce: String,
    val signatureHex: String
)

@Serializable
data class CompanionResponseEnvelope(
    val ok: Boolean,
    val requestId: String,
    val capability: CompanionCapability,
    val message: String,
    val payloadJson: String = "{}",
    val fileSha256Hex: String = "",
    val timestampEpochMs: Long,
    val signatureHex: String
)

object CompanionSecurity {
    const val MAX_CLOCK_SKEW_MS: Long = 60_000L
    const val MAX_FILE_BYTES: Int = 10 * 1024 * 1024 // 10 MB

    private val random = SecureRandom()

    fun generateNonce(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.toHex()
    }

    fun canonicalRequestPayload(
        requestId: String,
        deviceId: String,
        capability: CompanionCapability,
        timestampEpochMs: Long,
        nonce: String,
        argumentsJson: String
    ): String = "$requestId|$deviceId|${capability.name}|$timestampEpochMs|$nonce|$argumentsJson"

    fun canonicalResponsePayload(
        requestId: String,
        capability: CompanionCapability,
        ok: Boolean,
        timestampEpochMs: Long,
        fileSha256Hex: String,
        message: String
    ): String = "$requestId|${capability.name}|$ok|$timestampEpochMs|$fileSha256Hex|$message"

    fun signHmacSha256(secretBytes: ByteArray, payload: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secretBytes, "HmacSHA256"))
        return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).toHex()
    }

    fun verifyHmacSha256(secretBytes: ByteArray, payload: String, expectedHex: String): Boolean {
        val actual = runCatching { signHmacSha256(secretBytes, payload) }.getOrNull() ?: return false
        return MessageDigest.isEqual(
            actual.lowercase().toByteArray(Charsets.UTF_8),
            expectedHex.lowercase().toByteArray(Charsets.UTF_8)
        )
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    fun validateEndpointUrl(url: String, allowLoopbackCleartext: Boolean = false): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return "Malformed companion URL."
        val scheme = uri.scheme?.lowercase() ?: return "Companion URL missing scheme."
        val host = uri.host?.lowercase() ?: return "Companion URL missing host."
        if (scheme == "https") return null
        if (scheme == "http" && allowLoopbackCleartext && host in setOf("127.0.0.1", "localhost")) {
            return null
        }
        return "Companion URL must use https:// (cleartext allowed only for loopback tests)."
    }

    /**
     * Rejects path traversal, absolute paths, drive letters, backslashes, and control characters.
     */
    fun validateRelativePath(path: String): String? {
        if (path.isBlank()) return "Path must not be empty."
        if (path.any { it.code < 32 }) return "Path contains control characters."
        if (path.contains('\\')) return "Backslashes are not allowed."
        if (path.startsWith("/") || Regex("^[a-zA-Z]:").containsMatchIn(path)) {
            return "Absolute paths are not allowed."
        }
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            return "Path traversal segments are not allowed."
        }
        return null
    }

    fun isValidMacAddress(mac: String): Boolean =
        mac.trim().matches(Regex("^([0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}$"))

    fun buildWakeOnLanPacket(mac: String): ByteArray {
        require(isValidMacAddress(mac)) { "Invalid MAC address: $mac" }
        val macBytes = mac.trim()
            .split(':', '-')
            .map { it.toInt(16).toByte() }
            .toByteArray()
        val packet = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        for (i in 0 until 16) {
            System.arraycopy(macBytes, 0, packet, 6 + i * 6, 6)
        }
        return packet
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

/**
 * Bounded sliding-window replay guard enforcing timestamp freshness and nonce uniqueness.
 */
class CompanionReplayGuard(
    private val maxSkewMs: Long = CompanionSecurity.MAX_CLOCK_SKEW_MS,
    private val maxEntries: Int = 1_024
) {
    private val seen = LinkedHashMap<String, Long>(64, 0.75f, false)

    @Synchronized
    fun checkAndRecord(nonce: String, timestampEpochMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (nonce.isBlank()) return false
        if (kotlin.math.abs(nowMs - timestampEpochMs) > maxSkewMs) return false
        pruneExpired(nowMs)
        if (seen.containsKey(nonce)) return false
        seen[nonce] = nowMs
        while (seen.size > maxEntries) {
            val firstKey = seen.entries.iterator().next().key
            seen.remove(firstKey)
        }
        return true
    }

    private fun pruneExpired(nowMs: Long) {
        val cutoff = nowMs - (maxSkewMs * 2)
        val iter = seen.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value < cutoff) iter.remove() else break
        }
    }
}
