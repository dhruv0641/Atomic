package com.friday.assistant

import android.media.AudioManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.crypto.KeystoreCryptoManager
import com.friday.assistant.core.metrics.LatencyTracker
import com.friday.assistant.providers.FailoverProviderCoordinator
import com.friday.assistant.providers.LiveSessionOptions
import com.friday.assistant.providers.PcmResampler
import com.friday.assistant.providers.ProviderConnectionTester
import com.friday.assistant.providers.ProviderEvent
import com.friday.assistant.providers.SessionResumptionStore
import com.friday.assistant.settings.EncryptedKeyVault
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.tools.ToolRegistry
import com.friday.assistant.voice.LiveAsrSession
import com.friday.assistant.voice.OnDeviceAsrProbe
import com.friday.assistant.voice.TtsSpeechEngine
import com.friday.assistant.voice.VoiceConversationController
import com.friday.assistant.voice.VoiceState
import com.friday.assistant.wake.SherpaSileroVad
import com.friday.assistant.wake.WakeDetectionEvent
import com.friday.assistant.wake.WakeWordEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class Phase2ProvidersVoiceInstrumentedTest {

    private val servers = mutableListOf<MockWebServer>()

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.shutdown() } }
    }

    @Test
    fun deviceKeystoreTesterAndFailoverWorkOverLoopback() = runBlocking {
        withTimeout(25_000L) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val testDir = File(context.noBackupFilesDir, "p2_instr_${System.nanoTime()}").apply { mkdirs() }
            val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .build()

            try {
                val ds = PreferenceDataStoreFactory.create(scope = repoScope) {
                    File(testDir, "providers.preferences_pb")
                }
                val vault = EncryptedKeyVault(File(testDir, "keys.enc"), KeystoreCryptoManager())
                val audit = InMemoryAudit()
                val repo = ProviderRepository(ds, vault, audit)
                val tester = ProviderConnectionTester(repo, client, audit)

                val geminiServer = MockWebServer().also { it.start(); servers += it }
                geminiServer.enqueue(
                    MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            if (text.contains("setup")) {
                                webSocket.send("""{"setupComplete":{}}""")
                            }
                        }
                    })
                )
                geminiServer.enqueue(MockResponse().setResponseCode(503).setBody("Overloaded"))

                // 24kHz PCM tone for response simulation
                val tone = ShortArray(480) { i ->
                    (sin(2.0 * PI * 440.0 * i / 24_000.0) * 6000.0).toInt().toShort()
                }
                val toneB64 = PcmResampler.encodeBase64(PcmResampler.shortsToBytes(tone))

                val openAiServer = MockWebServer().also { it.start(); servers += it }
                openAiServer.enqueue(
                    MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                            webSocket.send("""{"type":"session.created"}""")
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            if (text.contains("session.update")) {
                                webSocket.send("""{"type":"session.updated"}""")
                            } else if (text.contains("response.create")) {
                                webSocket.send("""{"type":"response.output_audio.delta","delta":"$toneB64"}""")
                                webSocket.send("""{"type":"response.output_audio_transcript.done","transcript":"Failover active on device."}""")
                                webSocket.send("""{"type":"response.done","response":{"status":"completed","output":[]}}""")
                            }
                        }
                    })
                )

                val primary = ProviderConfig(
                    id = "p1",
                    name = "Gemini Primary",
                    type = ProviderType.GEMINI_LIVE,
                    baseUrl = "ws://127.0.0.1:${geminiServer.port}/ws",
                    model = "gemini-4-live",
                    priority = 1,
                    timeoutMs = 5_000L
                )
                val backup = ProviderConfig(
                    id = "p2",
                    name = "OpenAI Backup",
                    type = ProviderType.OPENAI_REALTIME,
                    baseUrl = "ws://127.0.0.1:${openAiServer.port}/v1/realtime",
                    model = "gpt-realtime-2.1",
                    priority = 2,
                    timeoutMs = 5_000L
                )
                repo.saveProvider(primary, "AIzaSyDeviceTestKeyOne123456")
                repo.saveProvider(backup, "sk-proj-DeviceTestKeyTwo123456")

                // Verify ProviderConnectionTester works with Keystore-encrypted key
                val testRes = tester.testProvider(primary)
                assertTrue("Tester should pass on loopback Gemini: ${testRes.detail}", testRes.success)

                // Now primary fails with 503 -> coordinator must fail over to OpenAI Realtime
                val coordinator = FailoverProviderCoordinator(
                    providerRepository = repo,
                    okHttpClient = client,
                    sessionResumptionStore = SessionResumptionStore(),
                    auditLogger = audit
                )
                val events = CopyOnWriteArrayList<ProviderEvent>()
                val job = launch {
                    coordinator.connect(
                        LiveSessionOptions(
                            model = "",
                            systemInstruction = "Test",
                            voiceName = "Default",
                            languageBcp47 = "en-IN"
                        )
                    ).collect { events += it }
                }

                while (events.none { it is ProviderEvent.Connected }) {
                    delay(25L)
                }
                coordinator.sendUserText("Hello Friday")
                while (events.none { it is ProviderEvent.TurnCompleted }) {
                    delay(25L)
                }
                coordinator.disconnect()
                job.join()

                val failover = events.filterIsInstance<ProviderEvent.FailoverOccurred>().single()
                assertEquals("Gemini Primary", failover.fromProviderName)
                assertEquals("OpenAI Backup", failover.toProviderName)
                assertTrue(events.any { it is ProviderEvent.AudioChunk })
                assertTrue(events.any { it is ProviderEvent.TranscriptDelta && it.text.contains("Failover active") })
            } finally {
                repoScope.cancel()
                testDir.deleteRecursively()
            }
        }
    }

    @Test
    fun ttsEngineInitializesAndStopsCleanlyOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tts = TtsSpeechEngine(context)
        try {
            val spoke = tts.speak("Friday Phase 2 check.", localeBcp47 = "en-IN", flushQueue = true)
            assertTrue("TTS should initialize and queue speech on OnePlus 12", spoke)
            delay(250L)
            tts.stop()
        } finally {
            tts.shutdown()
        }
    }

    @Test
    fun voiceControllerPlaysResampledAudioAndRestoresAudioMode() = runBlocking {
        withTimeout(25_000L) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val audioManager = context.getSystemService(AudioManager::class.java)
            if (audioManager.mode == AudioManager.MODE_IN_CALL ||
                audioManager.mode == AudioManager.MODE_RINGTONE
            ) {
                return@withTimeout
            }
            val modeBefore = audioManager.mode
            val testDir = File(context.noBackupFilesDir, "p2_ctrl_${System.nanoTime()}").apply { mkdirs() }
            val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .build()
            val tts = TtsSpeechEngine(context)
            val vad = SherpaSileroVad(context)

            try {
                val settingsDs = PreferenceDataStoreFactory.create(scope = repoScope) {
                    File(testDir, "settings.preferences_pb")
                }
                val providerDs = PreferenceDataStoreFactory.create(scope = repoScope) {
                    File(testDir, "providers.preferences_pb")
                }
                val audit = InMemoryAudit()
                val settingsRepo = SettingsRepository(settingsDs, audit)
                val vault = EncryptedKeyVault(File(testDir, "keys.enc"), KeystoreCryptoManager())
                val providerRepo = ProviderRepository(providerDs, vault, audit)

                // ~600ms of 24kHz sine audio split across 3 chunks
                val chunkTone = ShortArray(4800) { i ->
                    (sin(2.0 * PI * 440.0 * i / 24_000.0) * 5000.0).toInt().toShort()
                }
                val chunkB64 = PcmResampler.encodeBase64(PcmResampler.shortsToBytes(chunkTone))

                val geminiServer = MockWebServer().also { it.start(); servers += it }
                geminiServer.enqueue(
                    MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            when {
                                text.contains("\"setup\"") -> {
                                    webSocket.send("""{"setupComplete":{}}""")
                                }
                                text.contains("Say OK") -> {
                                    repeat(3) {
                                        webSocket.send(
                                            """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$chunkB64"}}]}}}"""
                                        )
                                    }
                                    webSocket.send(
                                        """{"serverContent":{"outputTranscription":{"text":"OK."},"turnComplete":true}}"""
                                    )
                                }
                            }
                        }
                    })
                )

                providerRepo.saveProvider(
                    ProviderConfig(
                        id = "g1",
                        name = "Gemini Loopback",
                        type = ProviderType.GEMINI_LIVE,
                        baseUrl = "ws://127.0.0.1:${geminiServer.port}/ws",
                        model = "gemini-4-live",
                        priority = 1,
                        timeoutMs = 5_000L
                    ),
                    "AIzaSyControllerTestKey12345"
                )

                val coordinator = FailoverProviderCoordinator(
                    providerRepository = providerRepo,
                    okHttpClient = client,
                    sessionResumptionStore = SessionResumptionStore(),
                    auditLogger = audit
                )
                val noopWake = object : WakeWordEngine {
                    override val detections: Flow<WakeDetectionEvent> = MutableStateFlow(
                        WakeDetectionEvent("Hey Friday", 0f, 0L)
                    )
                    override suspend fun start(keyword: String, sensitivity: Float, numThreads: Int) = Unit
                    override suspend fun stop() = Unit
                }
                val controller = VoiceConversationController(
                    context = context,
                    coordinator = coordinator,
                    settingsRepository = settingsRepo,
                    providerRepository = providerRepo,
                    sileroVad = vad,
                    liveAsrSession = LiveAsrSession(context, OnDeviceAsrProbe(context, noopWake)),
                    ttsSpeechEngine = tts,
                    toolRegistry = ToolRegistry(emptySet()),
                    latencyTracker = LatencyTracker(),
                    auditLogger = audit,
                    wakeWordEngine = noopWake
                )

                controller.sendTextPrompt("Say OK")

                while (controller.uiState.value.messages.none { !it.isUser && it.text.contains("OK") } ||
                    controller.uiState.value.voiceState != VoiceState.IDLE
                ) {
                    delay(40L)
                }

                val state = controller.uiState.value
                assertTrue("Expected first audio latency > 0", (state.lastFirstAudioLatencyMs ?: 0L) > 0L)
                assertEquals(AudioManager.MODE_IN_COMMUNICATION, audioManager.mode)

                controller.endSession()
                assertEquals(modeBefore, audioManager.mode)
            } finally {
                tts.shutdown()
                repoScope.cancel()
                testDir.deleteRecursively()
            }
        }
    }

    private class InMemoryAudit : AuditLogger {
        private val list = CopyOnWriteArrayList<AuditEvent>()
        private val flow = MutableStateFlow<List<AuditEvent>>(emptyList())
        override fun observeRecent(limit: Int): Flow<List<AuditEvent>> = flow
        override suspend fun log(event: AuditEvent) {
            list += event
            flow.value = list.toList()
        }
        override suspend fun clearAll() {
            list.clear()
            flow.value = emptyList()
        }
    }
}
