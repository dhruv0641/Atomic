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

    @Test
    fun liveAsrSessionRecoversTranscriptOverPcmPipeOnDeviceAndSystem() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var tts: android.speech.tts.TextToSpeech? = null
        val initOk = withTimeout(10_000L) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                tts = android.speech.tts.TextToSpeech(context) { status ->
                    if (cont.isActive) cont.resume(status == android.speech.tts.TextToSpeech.SUCCESS) {}
                }
            }
        }
        assertTrue(initOk && tts != null)
        val engine = tts!!
        val wavFile = File(context.cacheDir, "asr_reg_cmd.wav").apply { delete() }
        try {
            engine.language = java.util.Locale.forLanguageTag("en-IN")
            val synthOk = withTimeout(10_000L) {
                kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                    engine.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { if (cont.isActive) cont.resume(true) {} }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { if (cont.isActive) cont.resume(false) {} }
                        override fun onError(utteranceId: String?, errorCode: Int) { if (cont.isActive) cont.resume(false) {} }
                    })
                    engine.synthesizeToFile("turn on the flashlight", null, wavFile, "asr_reg_1")
                }
            }
            assertTrue(synthOk && wavFile.exists())
            val pcm16k = decodeWavTo16kPcmBytes(wavFile.readBytes())

            val noopWake = object : WakeWordEngine {
                override val detections: Flow<WakeDetectionEvent> = MutableStateFlow(
                    WakeDetectionEvent("Hey Friday", 0f, 0L)
                )
                override suspend fun start(keyword: String, sensitivity: Float, numThreads: Int) = Unit
                override suspend fun stop() = Unit
            }
            val liveAsr = LiveAsrSession(context, OnDeviceAsrProbe(context, noopWake))

            val testScope = this@runBlocking
            suspend fun runPipe(forceSystem: Boolean): com.friday.assistant.voice.AsrRecognitionOutcome {
                val pipe = android.os.ParcelFileDescriptor.createPipe()
                val readFd = pipe[0]
                val writeFd = pipe[1]
                val writerJob = testScope.launch(Dispatchers.IO) {
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(writeFd).use { out ->
                        var off = 0
                        while (off < pcm16k.size) {
                            val len = minOf(640, pcm16k.size - off)
                            out.write(pcm16k, off, len)
                            out.flush()
                            off += len
                            delay(20L)
                        }
                        val silence = ByteArray(640)
                        repeat(45) {
                            out.write(silence)
                            out.flush()
                            delay(20L)
                        }
                    }
                    runCatching { readFd.close() }
                }
                return try {
                    withTimeout(15_000L) {
                        liveAsr.recognizeFromPcmPipeForTest(
                            localeBcp47 = "en-IN",
                            audioSourcePipe = readFd,
                            forceSystemRecognizer = forceSystem
                        )
                    }
                } finally {
                    writerJob.join()
                }
            }

            val onDeviceOutcome = runPipe(forceSystem = false)
            assertTrue(
                "Expected on-device LiveAsrSession to recover speech over pipe, got=$onDeviceOutcome",
                onDeviceOutcome.text?.lowercase()?.contains("flashlight") == true
            )

            val systemOutcome = runPipe(forceSystem = true)
            assertTrue(
                "Expected system LiveAsrSession to recover speech over pipe, got=$systemOutcome",
                systemOutcome.text?.lowercase()?.contains("flashlight") == true
            )
        } finally {
            wavFile.delete()
            engine.shutdown()
        }
    }

    @Test
    fun voiceControllerQuickTapPromotesPttAndSuspendsCommunicationModeDuringAsr() = runBlocking {
        withTimeout(25_000L) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val audioManager = context.getSystemService(AudioManager::class.java)
            if (audioManager.mode == AudioManager.MODE_IN_CALL ||
                audioManager.mode == AudioManager.MODE_RINGTONE
            ) {
                return@withTimeout
            }
            val modeBefore = audioManager.mode
            val testDir = File(context.noBackupFilesDir, "p2_ptt_${System.nanoTime()}").apply { mkdirs() }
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

                val textServer = MockWebServer().also { it.start(); servers += it }
                textServer.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"choices":[{"message":{"content":"Ready."}}]}""")
                )

                providerRepo.saveProvider(
                    ProviderConfig(
                        id = "txt1",
                        name = "Compat Text",
                        type = ProviderType.OPENAI_COMPATIBLE_TEXT,
                        baseUrl = "http://127.0.0.1:${textServer.port}/v1",
                        model = "gpt-test",
                        priority = 1,
                        timeoutMs = 5_000L
                    ),
                    "sk-proj-TextTestKey123456"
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

                // Start a text session (which enters MODE_IN_COMMUNICATION for TTS)
                controller.sendTextPrompt("Hello")
                while (controller.uiState.value.messages.none { !it.isUser } ||
                    controller.uiState.value.voiceState != VoiceState.IDLE
                ) {
                    delay(40L)
                }
                assertTrue(controller.uiState.value.isSessionActive)

                // Quick press + release (< 450ms) should promote to Tap-to-Talk & clean mic mode
                controller.startPushToTalk()
                delay(80L)
                controller.stopPushToTalk(explicitTapDone = false)
                assertTrue(
                    "Quick tap on Hold-to-Talk must stay in LISTENING/PTT active",
                    controller.uiState.value.isPushToTalkActive
                )
                val waitStart = android.os.SystemClock.elapsedRealtime()
                while (audioManager.mode != modeBefore &&
                    android.os.SystemClock.elapsedRealtime() - waitStart < 1_500L
                ) {
                    delay(20L)
                }
                assertEquals(
                    "AudioManager mode must return to normal while ASR holds mic",
                    modeBefore,
                    audioManager.mode
                )

                controller.stopPushToTalk(explicitTapDone = true)
                controller.interrupt()
                controller.endSession()
                assertEquals(modeBefore, audioManager.mode)
            } finally {
                tts.shutdown()
                repoScope.cancel()
                testDir.deleteRecursively()
            }
        }
    }

    private fun decodeWavTo16kPcmBytes(bytes: ByteArray): ByteArray {
        val buf = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val channels = buf.getShort(22).toInt().coerceAtLeast(1)
        val sampleRate = buf.getInt(24).coerceAtLeast(8000)
        var pos = 12
        var dataStart = 44
        var dataLen = bytes.size - 44
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val sz = buf.getInt(pos + 4)
            if (id == "data") { dataStart = pos + 8; dataLen = sz.coerceAtMost(bytes.size - dataStart); break }
            pos += 8 + sz
        }
        val frames = dataLen / (2 * channels)
        val mono = ShortArray(frames)
        var off = dataStart
        for (i in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) { sum += buf.getShort(off).toInt(); off += 2 }
            mono[i] = (sum / channels).toShort()
        }
        val rawMono = PcmResampler.shortsToBytes(mono)
        return if (sampleRate == 16000) rawMono else PcmResampler.resamplePcm16Bytes(rawMono, sampleRate, 16000)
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
