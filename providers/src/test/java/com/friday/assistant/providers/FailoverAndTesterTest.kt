package com.friday.assistant.providers

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.crypto.SecretCipher
import com.friday.assistant.settings.EncryptedKeyVault
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class FailoverAndTesterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val servers = mutableListOf<MockWebServer>()

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.shutdown() } }
    }

    private fun newServer(): MockWebServer = MockWebServer().also {
        it.start()
        servers += it
    }

    private fun testClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    @Test
    fun `tester verifies Gemini Live, OpenAI Realtime, and REST text providers and redacts secrets on error`() = runBlocking {
        withTimeout(20_000L) {
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = createRepo(repoScope)
            val audit = RecordingAuditLogger()
            val tester = ProviderConnectionTester(repo, testClient(), audit)

            // 1. Gemini Live WS test
            val geminiServer = newServer()
            geminiServer.enqueue(
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text.contains("setup")) {
                            webSocket.send("""{"setupComplete":{}}""")
                        }
                    }
                })
            )
            val geminiConfig = ProviderConfig(
                id = "g1",
                name = "Gemini Live",
                type = ProviderType.GEMINI_LIVE,
                baseUrl = "ws://${geminiServer.hostName}:${geminiServer.port}/ws",
                model = "gemini-4-live",
                timeoutMs = 5_000L
            )
            val gKey = "AIzaSyGeminiTestSecret999999"
            repo.saveProvider(geminiConfig, gKey)
            val gRes = tester.testProvider(geminiConfig)
            assertTrue("Gemini test should succeed: ${gRes.detail}", gRes.success)

            // 2. OpenAI Realtime WS test (session.created -> session.update -> session.updated)
            val oaiServer = newServer()
            oaiServer.enqueue(
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("""{"type":"session.created"}""")
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text.contains("session.update")) {
                            webSocket.send("""{"type":"session.updated"}""")
                        }
                    }
                })
            )
            val oaiConfig = ProviderConfig(
                id = "o1",
                name = "OpenAI Realtime",
                type = ProviderType.OPENAI_REALTIME,
                baseUrl = "ws://${oaiServer.hostName}:${oaiServer.port}/v1/realtime",
                model = "gpt-realtime-2.1",
                timeoutMs = 5_000L
            )
            repo.saveProvider(oaiConfig, "sk-proj-OpenAiSecret12345678")
            val oRes = tester.testProvider(oaiConfig)
            assertTrue("OpenAI Realtime test should succeed: ${oRes.detail}", oRes.success)

            // 3. OpenAI-Compatible REST test + error secret redaction check
            val restServer = newServer()
            restServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[]}"""))
            val textKey = "sk-proj-TextSecretXYZ987654"
            restServer.enqueue(MockResponse().setResponseCode(401).setBody("Invalid token $textKey"))
            val restConfig = ProviderConfig(
                id = "t1",
                name = "Text API",
                type = ProviderType.OPENAI_COMPATIBLE_TEXT,
                baseUrl = restServer.url("/v1").toString(),
                model = "gpt-4o-mini",
                timeoutMs = 5_000L
            )
            repo.saveProvider(restConfig, textKey)
            val rOk = tester.testProvider(restConfig)
            assertTrue(rOk.success)

            val rFail = tester.testProvider(restConfig)
            assertFalse(rFail.success)
            assertFalse("API key must never leak in error output", rFail.detail.contains(textKey))
        } finally {
            repoScope.cancel()
        }
        }
    }

    @Test
    fun `coordinator fails over from failing primary to text provider and preserves transcript context`() = runBlocking {
        withTimeout(20_000L) {
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = createRepo(repoScope)
            val audit = RecordingAuditLogger()
            val store = SessionResumptionStore()
            store.appendTurn(isUser = true, text = "My name is Dhruv.")

            val primaryServer = newServer()
            primaryServer.enqueue(MockResponse().setResponseCode(503).setBody("Service Unavailable"))

            val backupServer = newServer()
            backupServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"choices":[{"message":{"content":"Hi Dhruv, I am on backup."}}]}""")
            )

            val primary = ProviderConfig(
                id = "p1",
                name = "Gemini Primary",
                type = ProviderType.GEMINI_LIVE,
                baseUrl = "ws://${primaryServer.hostName}:${primaryServer.port}/ws",
                model = "gemini-4-live",
                priority = 1,
                timeoutMs = 4_000L
            )
            val backup = ProviderConfig(
                id = "p2",
                name = "Backup Text",
                type = ProviderType.OPENAI_COMPATIBLE_TEXT,
                baseUrl = backupServer.url("/v1").toString(),
                model = "gpt-4o-mini",
                priority = 2,
                timeoutMs = 5_000L
            )
            repo.saveProvider(primary, "AIzaSyPrimaryFailoverKey123456")
            repo.saveProvider(backup, "sk-proj-BackupTextKey123456")

            val coordinator = FailoverProviderCoordinator(repo, testClient(), store, audit)
            val events = CopyOnWriteArrayList<ProviderEvent>()

            val collectJob = launch {
                coordinator.connect(
                    LiveSessionOptions(
                        model = "",
                        systemInstruction = "Be concise.",
                        voiceName = "Default",
                        languageBcp47 = "en-IN"
                    )
                ).collect { events += it }
            }

            // Wait until connected to backup, then send text turn
            while (events.none { it is ProviderEvent.Connected }) {
                kotlinx.coroutines.delay(25L)
            }
            coordinator.sendUserText("Who am I?")
            while (events.none { it is ProviderEvent.TurnCompleted }) {
                kotlinx.coroutines.delay(25L)
            }
            coordinator.disconnect()
            collectJob.join()

            assertTrue(events.any { it is ProviderEvent.FailoverOccurred })
            val failover = events.filterIsInstance<ProviderEvent.FailoverOccurred>().first()
            assertEquals("Gemini Primary", failover.fromProviderName)
            assertEquals("Backup Text", failover.toProviderName)

            val req = backupServer.takeRequest()
            val reqBody = req.body.readUtf8()
            assertTrue("Context summary must be injected on failover", reqBody.contains("My name is Dhruv."))
            assertTrue(events.any { it is ProviderEvent.TranscriptDelta && it.text.contains("Hi Dhruv") })
            assertTrue(audit.events.any { it.action == "PROVIDER_FAILOVER" })
        } finally {
            repoScope.cancel()
        }
        }
    }

    @Test
    fun `coordinator resumes Gemini Live session using stored handle after GoAway`() = runBlocking {
        withTimeout(20_000L) {
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = createRepo(repoScope)
            val audit = RecordingAuditLogger()
            val store = SessionResumptionStore()
            val setupFrames = CopyOnWriteArrayList<String>()

            val wsServer = newServer()
            // First connection sends handle + GoAway and closes cleanly from server side
            wsServer.enqueue(
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        setupFrames += text
                        webSocket.send("""{"setupComplete":{}}""")
                        webSocket.send("""{"sessionResumptionUpdate":{"newHandle":"resume-abc-777","resumable":true}}""")
                        webSocket.send("""{"goAway":{"timeLeft":"1s"}}""")
                        webSocket.close(1012, "Going away")
                    }
                })
            )
            // Second connection should receive setup containing handle resume-abc-777
            wsServer.enqueue(
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        setupFrames += text
                        webSocket.send("""{"setupComplete":{}}""")
                    }
                })
            )

            val gemini = ProviderConfig(
                id = "g-resume",
                name = "Gemini Resumable",
                type = ProviderType.GEMINI_LIVE,
                baseUrl = "ws://${wsServer.hostName}:${wsServer.port}/ws",
                model = "gemini-4-live",
                priority = 1,
                timeoutMs = 5_000L
            )
            repo.saveProvider(gemini, "AIzaSyResumableTestKey123456")

            val coordinator = FailoverProviderCoordinator(repo, testClient(), store, audit)
            val events = CopyOnWriteArrayList<ProviderEvent>()

            val job = launch {
                coordinator.connect(
                    LiveSessionOptions(
                        model = "",
                        systemInstruction = "Be concise.",
                        voiceName = "Default",
                        languageBcp47 = "en-IN"
                    )
                ).collect { events += it }
            }

            while (events.count { it is ProviderEvent.Connected } < 2) {
                kotlinx.coroutines.delay(25L)
            }
            coordinator.disconnect()
            job.join()

            assertEquals(2, setupFrames.size)
            assertFalse(setupFrames[0].contains("resume-abc-777"))
            assertTrue("Second setup must reuse resumption handle", setupFrames[1].contains("resume-abc-777"))
            assertTrue(audit.events.any { it.action == "SESSION_RESUMED" })
        } finally {
            repoScope.cancel()
        }
        }
    }

    @Test
    fun `nvidia nim and gemini text stream without JsonNull artifacts and support draft key test`() = runBlocking {
        withTimeout(20_000L) {
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = createRepo(repoScope)
            val audit = RecordingAuditLogger()
            val tester = ProviderConnectionTester(repo, testClient(), audit)

            // 1. Draft key test for NVIDIA NIM without saving first
            val nvidiaServer = newServer()
            nvidiaServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))
            nvidiaServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(
                        "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":null}}]}\n\n" +
                            "data: {\"choices\":[{\"delta\":{\"content\":\"Hello from NVIDIA\"}}]}\n\n" +
                            "data: [DONE]\n\n"
                    )
            )
            val nvKey = "nvapi-TestNvidiaSecretKey987654"
            val nvConfig = ProviderConfig(
                id = "draft-nv",
                name = "NVIDIA NIM",
                type = ProviderType.NVIDIA_NIM,
                baseUrl = nvidiaServer.url("/v1").toString(),
                model = "meta/llama-3.3-70b-instruct",
                priority = 1,
                timeoutMs = 5_000L
            )
            val draftRes = tester.testProvider(nvConfig, apiKeyOverride = nvKey)
            assertTrue("Draft NVIDIA key test should pass: ${draftRes.detail}", draftRes.success)

            // 2. Friendly Gemini Live model mismatch message
            val badGeminiServer = newServer()
            badGeminiServer.enqueue(
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        webSocket.close(1008, "models/gemini-3.5-flash-lite is not supported for bidiGenerateContent")
                    }
                })
            )
            val gKey = "AIzaSyGeminiLiveMismatch12345"
            val badGemini = ProviderConfig(
                id = "g-bad",
                name = "Gemini Live",
                type = ProviderType.GEMINI_LIVE,
                baseUrl = "ws://${badGeminiServer.hostName}:${badGeminiServer.port}/ws",
                model = "gemini-3.5-flash-lite",
                timeoutMs = 5_000L
            )
            val badRes = tester.testProvider(badGemini, apiKeyOverride = gKey)
            assertFalse(badRes.success)
            assertTrue(
                "Error message should suggest Gemini Text: ${badRes.detail}",
                badRes.detail.contains("Gemini Text")
            )

            // 3. Streaming SSE with content: null must not emit literal "null"
            repo.saveProvider(nvConfig, nvKey)
            val coordinator = FailoverProviderCoordinator(repo, testClient(), SessionResumptionStore(), audit)
            val events = CopyOnWriteArrayList<ProviderEvent>()
            val job = launch {
                coordinator.connect(
                    LiveSessionOptions(
                        model = "",
                        systemInstruction = "Be concise.",
                        voiceName = "Default",
                        languageBcp47 = "en-IN"
                    )
                ).collect { events += it }
            }
            while (events.none { it is ProviderEvent.Connected }) {
                kotlinx.coroutines.delay(25L)
            }
            coordinator.sendUserText("Hi")
            while (events.none { it is ProviderEvent.TurnCompleted }) {
                kotlinx.coroutines.delay(25L)
            }
            coordinator.disconnect()
            job.join()

            val assistantTexts = events.filterIsInstance<ProviderEvent.TranscriptDelta>()
                .filter { !it.isUser }
                .joinToString("") { it.text }
            assertFalse("Must never emit literal 'null' from JsonNull delta", assistantTexts.contains("null"))
            assertTrue(assistantTexts.contains("Hello from NVIDIA"))
        } finally {
            repoScope.cancel()
        }
        }
    }

    private fun createRepo(scope: CoroutineScope): ProviderRepository {
        val dir = tempFolder.newFolder("ds_${System.nanoTime()}")
        val ds = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "providers.preferences_pb") }
        return ProviderRepository(ds, EncryptedKeyVault(File(dir, "vault.enc"), LocalAesCipher()))
    }

    private class RecordingAuditLogger : AuditLogger {
        val events = CopyOnWriteArrayList<AuditEvent>()
        private val flow = MutableStateFlow<List<AuditEvent>>(emptyList())

        override fun observeRecent(limit: Int): Flow<List<AuditEvent>> = flow

        override suspend fun log(event: AuditEvent) {
            events += event
            flow.value = events.toList()
        }

        override suspend fun clearAll() {
            events.clear()
            flow.value = emptyList()
        }
    }

    private class LocalAesCipher : SecretCipher {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply {
            init(256, SecureRandom())
        }.generateKey()

        override fun encrypt(plaintext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plaintext)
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
}
