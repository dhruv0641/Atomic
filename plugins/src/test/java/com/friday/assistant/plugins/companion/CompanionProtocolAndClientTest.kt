package com.friday.assistant.plugins.companion

import com.friday.assistant.core.companion.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class CompanionProtocolAndClientTest {

    private val servers = mutableListOf<MockWebServer>()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.shutdown() } }
    }

    private fun testSecret(): ByteArray = ByteArray(32) { (it + 1).toByte() }

    private fun testBundle(url: String, expiresOffsetMs: Long = 3_600_000L): CompanionPairingBundle {
        val now = System.currentTimeMillis()
        return CompanionPairingBundle(
            deviceId = "pc-dellg15",
            deviceName = "Dell G15",
            endpointUrl = url,
            certSha256Hex = "a".repeat(64),
            sharedSecretBase64 = Base64.getEncoder().encodeToString(testSecret()),
            allowedCapabilities = setOf(CompanionCapability.STATUS, CompanionCapability.FILE_LIST),
            issuedAtEpochMs = now - 1_000L,
            expiresAtEpochMs = now + expiresOffsetMs,
            macAddress = "AA:BB:CC:DD:EE:FF"
        )
    }

    @Test
    fun `validates paths, urls, wol packets, and replay guard`() {
        assertNull(CompanionSecurity.validateRelativePath("docs/report.pdf"))
        assertNotNull(CompanionSecurity.validateRelativePath("../secret.txt"))
        assertNotNull(CompanionSecurity.validateRelativePath("/etc/passwd"))
        assertNotNull(CompanionSecurity.validateRelativePath("C:/Windows/System32"))
        assertNotNull(CompanionSecurity.validateRelativePath("docs\\file.txt"))

        assertNull(CompanionSecurity.validateEndpointUrl("https://192.168.1.50:8443"))
        assertNotNull(CompanionSecurity.validateEndpointUrl("http://192.168.1.50:8443", allowLoopbackCleartext = false))
        assertNull(CompanionSecurity.validateEndpointUrl("http://127.0.0.1:8443", allowLoopbackCleartext = true))

        val wol = CompanionSecurity.buildWakeOnLanPacket("AA:BB:CC:DD:EE:FF")
        assertEquals(102, wol.size)
        assertTrue((0 until 6).all { wol[it] == 0xFF.toByte() })

        val replay = CompanionReplayGuard()
        val now = 1_000_000L
        assertTrue(replay.checkAndRecord("n1", now, now))
        assertFalse("Duplicate nonce must be rejected", replay.checkAndRecord("n1", now, now + 100L))
        assertFalse("Stale timestamp must be rejected", replay.checkAndRecord("n2", now - 120_000L, now))
    }

    @Test
    fun `loopback client verifies mutual hmac response and rejects tampered signature`() = runBlocking {
        val server = MockWebServer().also { it.start(); servers += it }
        val client = CompanionClient(OkHttpClient(), allowLoopbackCleartext = true)
        val bundle = testBundle(server.url("/").toString().trimEnd('/'))
        val secret = testSecret()

        // 1. Valid signed response
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val reqEnv = json.decodeFromString<CompanionRequestEnvelope>(request.body.readUtf8())
                val reqCanonical = CompanionSecurity.canonicalRequestPayload(
                    reqEnv.requestId, reqEnv.deviceId, reqEnv.capability, reqEnv.timestampEpochMs, reqEnv.nonce, reqEnv.argumentsJson
                )
                assertTrue(CompanionSecurity.verifyHmacSha256(secret, reqCanonical, reqEnv.signatureHex))

                val ts = System.currentTimeMillis()
                val msg = "Dell G15 online"
                val sig = CompanionSecurity.signHmacSha256(
                    secret,
                    CompanionSecurity.canonicalResponsePayload(reqEnv.requestId, reqEnv.capability, true, ts, "", msg)
                )
                val resp = CompanionResponseEnvelope(true, reqEnv.requestId, reqEnv.capability, msg, "{}", "", ts, sig)
                return MockResponse().setResponseCode(200).setBody(json.encodeToString(CompanionResponseEnvelope.serializer(), resp))
            }
        }

        val okResult = client.sendCommand(bundle, CompanionCapability.STATUS)
        assertTrue(okResult is CompanionResult.Success)
        assertEquals("Dell G15 online", (okResult as CompanionResult.Success).response.message)

        // 2. Tampered signature must be rejected
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val reqEnv = json.decodeFromString<CompanionRequestEnvelope>(request.body.readUtf8())
                val resp = CompanionResponseEnvelope(
                    true, reqEnv.requestId, reqEnv.capability, "spoofed", "{}", "", System.currentTimeMillis(), "0".repeat(64)
                )
                return MockResponse().setResponseCode(200).setBody(json.encodeToString(CompanionResponseEnvelope.serializer(), resp))
            }
        }
        val badSig = client.sendCommand(bundle, CompanionCapability.STATUS)
        assertTrue(badSig is CompanionResult.Rejected)

        // 3. Private mode, expired bundle, and disallowed capability must all be rejected without hitting network
        val before = server.requestCount
        assertTrue(client.sendCommand(bundle, CompanionCapability.STATUS, privateMode = true) is CompanionResult.Rejected)
        assertTrue(client.sendCommand(testBundle(bundle.endpointUrl, expiresOffsetMs = -5_000L), CompanionCapability.STATUS) is CompanionResult.Rejected)
        assertTrue(client.sendCommand(bundle, CompanionCapability.SHUTDOWN) is CompanionResult.Rejected)
        assertEquals(before, server.requestCount)
    }
}
