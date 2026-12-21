package com.friday.assistant

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.companion.CompanionCapability
import com.friday.assistant.core.companion.CompanionPairingBundle
import com.friday.assistant.plugins.companion.CompanionResult
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Opt-in live LAN TLS pairing verification (OnePlus 12 <-> Dell G15).
 * Skipped automatically unless `-e companionPairingPath <abs-path-in-app-files>` is supplied.
 */
@RunWith(AndroidJUnit4::class)
class CompanionLivePairingInstrumentedTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun liveTlsPairingMutualHmacPinningPrivacyAndRevokeWorkEndToEnd() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val pairingPath = args.getString("companionPairingPath")
        assumeTrue("No companionPairingPath supplied; skipping live LAN test.", !pairingPath.isNullOrBlank())

        val file = File(pairingPath!!)
        assertTrue("Pairing bundle file missing: $pairingPath", file.isFile)
        val raw = file.readText(Charsets.UTF_8).trimStart('\uFEFF').trim()
        val bundle = json.decodeFromString<CompanionPairingBundle>(raw)

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, PrivacyBoundaryDependencies::class.java)
        val store = deps.companionPairingStore()
        val client = deps.companionClient()

        // 1. Android 17 local network permission must be granted.
        assertTrue("ACCESS_LOCAL_NETWORK must be granted", client.hasLocalNetworkPermission())

        // 2. Save encrypted bundle and confirm Keystore-backed round-trip.
        assertTrue("Bundle save failed", store.save(bundle, allowLoopbackCleartext = false).isSuccess)
        val loaded = store.load()
        assertNotNull("Encrypted bundle failed to reload", loaded)
        assertEquals(bundle.deviceId, loaded!!.deviceId)

        // 3. Live HTTPS + pinned leaf SHA-256 + mutual HMAC STATUS.
        val statusRes = client.sendCommand(loaded, CompanionCapability.STATUS, privateMode = false)
        assertTrue("Expected Success for STATUS, got: $statusRes", statusRes is CompanionResult.Success)
        val statusEnvelope = (statusRes as CompanionResult.Success).response
        assertTrue("STATUS response ok=false: ${statusEnvelope.message}", statusEnvelope.ok)

        // 4. Live sandboxed FILE_LIST.
        val listRes = client.sendCommand(loaded, CompanionCapability.FILE_LIST, """{"path":""}""", privateMode = false)
        assertTrue("Expected Success for FILE_LIST, got: $listRes", listRes is CompanionResult.Success)

        // 5. Path traversal must be rejected.
        val traversalRes = client.sendCommand(
            loaded,
            CompanionCapability.FILE_DOWNLOAD,
            """{"path":"../secret.txt"}""",
            privateMode = false
        )
        assertTrue("Expected Rejected for path traversal, got: $traversalRes", traversalRes is CompanionResult.Rejected)

        // 6. Mismatched TLS certificate pin must fail closed.
        val wrongPin = loaded.copy(certSha256Hex = "0".repeat(64))
        val pinRes = client.sendCommand(wrongPin, CompanionCapability.STATUS, privateMode = false)
        assertTrue("Wrong TLS pin must not succeed, got: $pinRes", pinRes !is CompanionResult.Success)

        // 7. Private Mode must block companion network traffic.
        val privRes = client.sendCommand(loaded, CompanionCapability.STATUS, privateMode = true)
        assertTrue("Private Mode must reject companion command, got: $privRes", privRes is CompanionResult.Rejected)

        // 8. Verify revocation wipes encrypted store, then leave live pairing saved if requested.
        assertTrue("Revoke must delete encrypted pairing file", store.revoke())
        assertNull("Loaded pairing must be null after revoke", store.load())

        if (args.getString("keepPaired") == "true") {
            assertTrue(store.save(bundle, allowLoopbackCleartext = false).isSuccess)
        }
    }
}
