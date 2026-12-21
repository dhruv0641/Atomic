package com.friday.assistant.plugins.companion

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.companion.*
import com.friday.assistant.core.crypto.SecretCipher
import com.friday.assistant.core.safety.RiskLevel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

sealed interface CompanionResult {
    data class Success(val response: CompanionResponseEnvelope) : CompanionResult
    data class Offline(val reason: String) : CompanionResult
    data class Rejected(val reason: String) : CompanionResult
}

/**
 * Encrypted local pairing store for Dell G15 companion bundles (no plaintext secrets on disk).
 */
@Singleton
class CompanionPairingStore @Inject constructor(
    @ApplicationContext context: Context,
    private val secretCipher: SecretCipher
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file = File(context.noBackupFilesDir, "friday_vault/companion_pairing.enc")

    fun save(bundle: CompanionPairingBundle, allowLoopbackCleartext: Boolean = false): Result<Unit> {
        val error = bundle.validate(allowLoopbackCleartext)
        if (error != null) return Result.failure(IllegalArgumentException(error))
        file.parentFile?.mkdirs()
        val encrypted = secretCipher.encrypt(json.encodeToString(bundle).toByteArray(Charsets.UTF_8))
        file.writeBytes(encrypted)
        return Result.success(Unit)
    }

    fun load(): CompanionPairingBundle? {
        if (!file.isFile) return null
        return runCatching {
            val plain = secretCipher.decrypt(file.readBytes())
            json.decodeFromString<CompanionPairingBundle>(String(plain, Charsets.UTF_8))
        }.getOrNull()
    }

    fun revoke(): Boolean = if (file.exists()) file.delete() else false
}

/**
 * Authenticated, pinned-TLS, mutual-HMAC client for the Dell G15 companion daemon (P9-3).
 */
@Singleton
class CompanionClient private constructor(
    private val context: Context?,
    private val pairingStore: CompanionPairingStore?,
    private val auditLogger: AuditLogger?,
    private val baseClient: OkHttpClient,
    private val allowLoopback: Boolean
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        pairingStore: CompanionPairingStore,
        auditLogger: AuditLogger,
        baseClient: OkHttpClient
    ) : this(context, pairingStore, auditLogger, baseClient, allowLoopback = false)

    constructor(baseClient: OkHttpClient, allowLoopbackCleartext: Boolean = true) : this(
        context = null,
        pairingStore = null,
        auditLogger = null,
        baseClient = baseClient,
        allowLoopback = allowLoopbackCleartext
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    fun hasLocalNetworkPermission(): Boolean {
        val ctx = context ?: return true
        return if (Build.VERSION.SDK_INT >= 37) {
            ContextCompat.checkSelfPermission(ctx, "android.permission.ACCESS_LOCAL_NETWORK") ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun pairedDevice(): CompanionPairingBundle? = pairingStore?.load()

    suspend fun sendCommand(
        bundle: CompanionPairingBundle,
        capability: CompanionCapability,
        argumentsJson: String = "{}",
        privateMode: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): CompanionResult = withContext(Dispatchers.IO) {
        if (privateMode) {
            return@withContext CompanionResult.Rejected("Private Mode blocks companion PC communication.")
        }
        val validationError = bundle.validate(allowLoopback)
        if (validationError != null) {
            return@withContext CompanionResult.Rejected(validationError)
        }
        if (bundle.isExpired(nowMs)) {
            return@withContext CompanionResult.Rejected("Companion pairing has expired. Re-pair with Dell G15.")
        }
        if (capability !in bundle.allowedCapabilities) {
            return@withContext CompanionResult.Rejected("Capability ${capability.name} is not allowed for ${bundle.deviceName}.")
        }
        if (!hasLocalNetworkPermission()) {
            return@withContext CompanionResult.Offline("Android 17 Local Network permission (ACCESS_LOCAL_NETWORK) is not granted.")
        }

        if (capability == CompanionCapability.WAKE_ON_LAN) {
            val mac = bundle.macAddress
                ?: return@withContext CompanionResult.Rejected("No MAC address configured for Wake-on-LAN.")
            return@withContext sendWakeOnLan(bundle, mac, nowMs)
        }

        val secretBytes = Base64.getDecoder().decode(bundle.sharedSecretBase64)
        val requestId = UUID.randomUUID().toString()
        val nonce = CompanionSecurity.generateNonce()
        val canonicalReq = CompanionSecurity.canonicalRequestPayload(
            requestId = requestId,
            deviceId = bundle.deviceId,
            capability = capability,
            timestampEpochMs = nowMs,
            nonce = nonce,
            argumentsJson = argumentsJson
        )
        val envelope = CompanionRequestEnvelope(
            requestId = requestId,
            deviceId = bundle.deviceId,
            capability = capability,
            argumentsJson = argumentsJson,
            timestampEpochMs = nowMs,
            nonce = nonce,
            signatureHex = CompanionSecurity.signHmacSha256(secretBytes, canonicalReq)
        )

        val client = buildClientForBundle(bundle)
        val url = bundle.endpointUrl.trimEnd('/') + "/v1/command"
        val httpReq = Request.Builder()
            .url(url)
            .post(json.encodeToString(envelope).toRequestBody(jsonMedia))
            .build()

        val result = try {
            client.newCall(httpReq).execute().use { resp ->
                val rawBody = resp.body.string()
                if (!resp.isSuccessful) {
                    return@use CompanionResult.Rejected("Companion returned HTTP ${resp.code}: ${rawBody.take(160)}")
                }
                val parsed = runCatching { json.decodeFromString<CompanionResponseEnvelope>(rawBody) }
                    .getOrElse { return@use CompanionResult.Rejected("Malformed companion response envelope.") }

                if (parsed.requestId != requestId) {
                    return@use CompanionResult.Rejected("Response requestId mismatch (possible replay/MITM).")
                }
                if (parsed.capability != capability) {
                    return@use CompanionResult.Rejected("Response capability mismatch.")
                }
                if (kotlin.math.abs(System.currentTimeMillis() - parsed.timestampEpochMs) > CompanionSecurity.MAX_CLOCK_SKEW_MS) {
                    return@use CompanionResult.Rejected("Companion response timestamp outside allowed skew window.")
                }
                val canonicalResp = CompanionSecurity.canonicalResponsePayload(
                    requestId = parsed.requestId,
                    capability = parsed.capability,
                    ok = parsed.ok,
                    timestampEpochMs = parsed.timestampEpochMs,
                    fileSha256Hex = parsed.fileSha256Hex,
                    message = parsed.message
                )
                if (!CompanionSecurity.verifyHmacSha256(secretBytes, canonicalResp, parsed.signatureHex)) {
                    return@use CompanionResult.Rejected("Companion response signature verification failed.")
                }
                CompanionResult.Success(parsed)
            }
        } catch (io: IOException) {
            CompanionResult.Offline("Companion PC unreachable: ${io.message ?: "connection failed"}")
        } catch (e: Exception) {
            CompanionResult.Rejected(e.message ?: "Companion request failed.")
        }

        auditLogger?.log(
            AuditEvent(
                category = "COMPANION_PC",
                action = "companion_${capability.name.lowercase()}",
                summary = "${bundle.deviceName}: " + when (result) {
                    is CompanionResult.Success -> result.response.message.take(120)
                    is CompanionResult.Offline -> result.reason.take(120)
                    is CompanionResult.Rejected -> result.reason.take(120)
                },
                riskLevel = if (capability.requiresConfirmation) RiskLevel.HIGH else RiskLevel.READ,
                outcome = when (result) {
                    is CompanionResult.Success -> if (result.response.ok) "SUCCESS" else "FAILED"
                    is CompanionResult.Offline -> "OFFLINE"
                    is CompanionResult.Rejected -> "REJECTED"
                }
            )
        )
        result
    }

    private fun sendWakeOnLan(bundle: CompanionPairingBundle, mac: String, nowMs: Long): CompanionResult {
        return try {
            val packetBytes = CompanionSecurity.buildWakeOnLanPacket(mac)
            val broadcast = InetAddress.getByName("255.255.255.255")
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.send(DatagramPacket(packetBytes, packetBytes.size, broadcast, 9))
            }
            val secretBytes = Base64.getDecoder().decode(bundle.sharedSecretBase64)
            val reqId = UUID.randomUUID().toString()
            val msg = "Wake-on-LAN magic packet broadcast for ${bundle.deviceName} ($mac)."
            val sig = CompanionSecurity.signHmacSha256(
                secretBytes,
                CompanionSecurity.canonicalResponsePayload(reqId, CompanionCapability.WAKE_ON_LAN, true, nowMs, "", msg)
            )
            CompanionResult.Success(
                CompanionResponseEnvelope(
                    ok = true,
                    requestId = reqId,
                    capability = CompanionCapability.WAKE_ON_LAN,
                    message = msg,
                    timestampEpochMs = nowMs,
                    signatureHex = sig
                )
            )
        } catch (io: IOException) {
            CompanionResult.Offline("Wake-on-LAN blocked or failed: ${io.message}")
        }
    }

    private fun buildClientForBundle(bundle: CompanionPairingBundle): OkHttpClient {
        val builder = baseClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)

        if (bundle.endpointUrl.trim().startsWith("https://", ignoreCase = true) &&
            bundle.certSha256Hex.matches(Regex("^[0-9a-fA-F]{64}$"))
        ) {
            val expectedPin = bundle.certSha256Hex.lowercase()
            val trustManager = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    val leaf = chain.firstOrNull()
                        ?: throw java.security.cert.CertificateException("Empty server certificate chain.")
                    val digestHex = MessageDigest.getInstance("SHA-256")
                        .digest(leaf.encoded)
                        .joinToString("") { "%02x".format(it) }
                    if (!MessageDigest.isEqual(
                            digestHex.toByteArray(Charsets.UTF_8),
                            expectedPin.toByteArray(Charsets.UTF_8)
                        )
                    ) {
                        throw java.security.cert.CertificateException("Companion TLS certificate pin mismatch.")
                    }
                }
            }
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(trustManager), SecureRandom())
            builder.sslSocketFactory(sslContext.socketFactory, trustManager)
            builder.hostnameVerifier { _, _ -> true } // Authenticity enforced strictly by leaf cert SHA-256 pin
        }
        return builder.build()
    }
}
