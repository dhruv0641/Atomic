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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.flow.first

@RunWith(AndroidJUnit4::class)
class Phase2ProvidersVoiceInstrumentedTest {

    private val servers = mutableListOf<MockWebServer>()
    private var savedWakeEnabled: Boolean? = null

    private fun entryPoint(): com.friday.assistant.system.FridaySystemEntryPoint {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        return dagger.hilt.android.EntryPointAccessors.fromApplication(
            appContext,
            com.friday.assistant.system.FridaySystemEntryPoint::class.java
        )
    }

    @Before
    fun isolateMicAndWakeServiceBeforeTest(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        // Fresh test installations must not depend on a previous manual permission grant.
        if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName, android.Manifest.permission.RECORD_AUDIO
            )
        }
        val ep = entryPoint()
        val current = ep.settingsRepository().settings.first()
        savedWakeEnabled = current.wakeWordEnabled
        if (current.wakeWordEnabled) {
            ep.settingsRepository().update { it.copy(wakeWordEnabled = false) }
        }
        com.friday.assistant.system.FridayAssistantService.stopService(context)
        ep.voiceController().interrupt()
        ep.voiceController().endSession()
        ep.wakeWordEngine().stop()
        ep.audioSessionManager().revokeCurrent()
        withTimeout(3_000L) {
            while (ep.wakeWordEngine().diagnostics.value.isCapturing ||
                ep.wakeRuntimeRegistry().state.value.isServiceRunning
            ) {
                delay(25L)
            }
        }
    }

    @After
    fun tearDown(): Unit = runBlocking {
        servers.forEach { runCatching { it.shutdown() } }
        servers.clear()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ep = entryPoint()
        ep.voiceController().interrupt()
        ep.voiceController().endSession()
        ep.wakeWordEngine().stop()
        ep.audioSessionManager().revokeCurrent()
        com.friday.assistant.system.FridayAssistantService.stopService(context)
        savedWakeEnabled?.let { wasEnabled ->
            ep.settingsRepository().update { it.copy(wakeWordEnabled = wasEnabled) }
        }
    }

    @Test
    fun textToolCallsPreserveGeminiSignaturesInStreamingAndJsonHistory() = runBlocking {
        withTimeout(20_000L) {
            for (streaming in listOf(true, false)) {
                val server = MockWebServer().also { it.start(); servers += it }
                val toolCall = """{"id":"call_signature","type":"function","function":{"name":"set_torch","arguments":"{\"action\":\"on\"}"},"extra_content":{"google":{"thought_signature":"opaque-test-signature"}}}"""
                if (streaming) {
                    server.enqueue(MockResponse().addHeader("Content-Type", "text/event-stream")
                        .setBody("data: {\"choices\":[{\"delta\":{\"tool_calls\":[$toolCall]}}]}\n\ndata: [DONE]\n\n"))
                } else {
                    server.enqueue(MockResponse().addHeader("Content-Type", "application/json")
                        .setBody("""{"choices":[{"message":{"role":"assistant","tool_calls":[$toolCall]}}]}"""))
                }
                server.enqueue(MockResponse().addHeader("Content-Type", "application/json")
                    .setBody("""{"choices":[{"message":{"role":"assistant","content":"Done."}}]}"""))
                val provider = com.friday.assistant.providers.OpenAiCompatibleTextProvider(
                    ProviderConfig(id = "signature", name = "Gemini Text",
                        type = ProviderType.OPENAI_COMPATIBLE_TEXT,
                        baseUrl = "http://127.0.0.1:${server.port}/v1",
                        model = "gemini-test", priority = 1, timeoutMs = 5_000L),
                    "test-key", OkHttpClient()
                )
                val events = CopyOnWriteArrayList<ProviderEvent>()
                val connection = launch {
                    provider.connect(LiveSessionOptions(model = "gemini-test",
                        systemInstruction = "Test", voiceName = "Default",
                        languageBcp47 = "en-IN")).collect { events += it }
                }
                try {
                    while (events.none { it is ProviderEvent.Connected }) delay(10L)
                    delay(30L)
                    provider.sendUserText("Turn on flashlight")
                    while (events.none { it is ProviderEvent.ToolCallRequested }) delay(10L)
                    provider.sendToolResult("call_signature", """{"success":true}""")
                    server.takeRequest(2, TimeUnit.SECONDS)
                    val followup = server.takeRequest(2, TimeUnit.SECONDS)
                    val payload = kotlinx.serialization.json.Json.parseToJsonElement(followup!!.body.readUtf8())
                        as kotlinx.serialization.json.JsonObject
                    val history = payload["messages"] as kotlinx.serialization.json.JsonArray
                    val assistant = history.filterIsInstance<kotlinx.serialization.json.JsonObject>()
                        .first { it.containsKey("tool_calls") }
                    val calls = assistant["tool_calls"] as kotlinx.serialization.json.JsonArray
                    val preserved = calls[0] as kotlinx.serialization.json.JsonObject
                    assertEquals("Tool metadata must survive streaming=$streaming",
                        kotlinx.serialization.json.Json.parseToJsonElement(toolCall), preserved)
                    assertTrue(events.none { it is ProviderEvent.Error })
                } finally {
                    provider.disconnect()
                    connection.cancel()
                }
            }
        }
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
            val spoke = tts.speakAndAwait("Friday Phase 2 check.", localeBcp47 = "en-IN", flushQueue = true)
            assertTrue("TTS should finish speech successfully on the device", spoke)
            assertTrue("TTS should be idle after completion", !tts.isSpeaking.value)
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
                // A recognizer may reject the input without draining it. Blocking writes
                // then prevent the test coroutine (and its timeout) from ever completing.
                val flags = android.system.Os.fcntlInt(writeFd.fileDescriptor, android.system.OsConstants.F_GETFL, 0)
                android.system.Os.fcntlInt(writeFd.fileDescriptor, android.system.OsConstants.F_SETFL,
                    flags or android.system.OsConstants.O_NONBLOCK)
                val writerJob = testScope.launch(Dispatchers.IO) {
                    suspend fun writeChunk(bytes: ByteArray, start: Int, size: Int) {
                        var sent = 0
                        while (sent < size) {
                            delay(1L) // Cancellation point even when the pipe remains writable.
                            try {
                                sent += android.system.Os.write(writeFd.fileDescriptor, bytes, start + sent, size - sent)
                            } catch (error: android.system.ErrnoException) {
                                if (error.errno != android.system.OsConstants.EAGAIN) throw error
                                delay(10L)
                            }
                        }
                    }
                    var off = 0
                    while (off < pcm16k.size) {
                        val len = minOf(640, pcm16k.size - off)
                        writeChunk(pcm16k, off, len)
                        off += len
                        delay(20L)
                    }
                    val silence = ByteArray(640)
                    repeat(45) {
                        writeChunk(silence, 0, silence.size)
                        delay(20L)
                    }
                    writeFd.close() // Signal end of input to recognizers that wait for EOF.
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
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        writerJob.cancel()
                        writerJob.join()
                        runCatching { writeFd.close() }
                        runCatching { readFd.close() }
                    }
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

                // A text provider must leave the phone microphone in normal audio mode.
                controller.sendTextPrompt("Hello")
                while (controller.uiState.value.messages.none { !it.isUser } ||
                    controller.uiState.value.voiceState != VoiceState.IDLE
                ) {
                    delay(40L)
                }
                assertTrue(controller.uiState.value.isSessionActive)
                assertEquals("Text session must not retain call audio mode", modeBefore, audioManager.mode)

                // Quick press + release (< 450ms) should promote to Tap-to-Talk & appropriate mic mode
                val hasBluetoothMic = audioManager.availableCommunicationDevices.any {
                    it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                val expectedAsrMode = if (hasBluetoothMic) AudioManager.MODE_IN_COMMUNICATION else modeBefore

                controller.startPushToTalk()
                delay(80L)
                controller.stopPushToTalk(explicitTapDone = false)
                assertTrue(
                    "Quick tap on Hold-to-Talk must stay in LISTENING/PTT active",
                    controller.uiState.value.isPushToTalkActive
                )
                val waitStart = android.os.SystemClock.elapsedRealtime()
                while (audioManager.mode != expectedAsrMode &&
                    android.os.SystemClock.elapsedRealtime() - waitStart < 1_500L
                ) {
                    delay(20L)
                }
                assertEquals(
                    if (hasBluetoothMic) {
                        "AudioManager mode must enter communication mode while BT headset ASR holds mic"
                    } else {
                        "AudioManager mode must return to normal while ASR holds mic"
                    },
                    expectedAsrMode,
                    audioManager.mode
                )

                controller.stopPushToTalk(explicitTapDone = true)
                controller.interrupt()
                val restoreWaitStart = android.os.SystemClock.elapsedRealtime()
                while (audioManager.mode != modeBefore &&
                    android.os.SystemClock.elapsedRealtime() - restoreWaitStart < 1_500L
                ) {
                    delay(20L)
                }
                assertEquals("Ending the first ASR turn must not restore call mode", modeBefore, audioManager.mode)
                controller.startPushToTalk()
                delay(80L)
                controller.stopPushToTalk(explicitTapDone = false)
                assertTrue("Second mic turn must start", controller.uiState.value.isPushToTalkActive)
                val secondWaitStart = android.os.SystemClock.elapsedRealtime()
                while (audioManager.mode != expectedAsrMode &&
                    android.os.SystemClock.elapsedRealtime() - secondWaitStart < 1_500L
                ) {
                    delay(20L)
                }
                assertEquals(
                    if (hasBluetoothMic) {
                        "Second BT ASR turn must use communication mic mode"
                    } else {
                        "Second ASR turn must use normal mic mode"
                    },
                    expectedAsrMode,
                    audioManager.mode
                )
                controller.interrupt()
                controller.endSession()
                assertEquals(modeBefore, audioManager.mode)
            } finally {
                runCatching { /* ensure clean shutdown */ }
                tts.shutdown()
                repoScope.cancel()
                testDir.deleteRecursively()
            }
        }
    }

    @Test
    fun diagnoseLiveMicAndSpeechRecognizerOnDevice() = runBlocking {
        withTimeout(45_000L) {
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
            val wavFile = File(context.cacheDir, "diag_cmd.wav").apply { delete() }
            val audioManager = context.getSystemService(AudioManager::class.java)
            val previousMusicVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxMusicVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val targetTestVolume = (maxMusicVolume * 0.65f).toInt().coerceAtLeast(1)
            val adjustedVolume = previousMusicVolume < targetTestVolume
            if (adjustedVolume) {
                runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetTestVolume, 0) }
            }
            val effectiveMusicVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            org.junit.Assume.assumeTrue(
                "STREAM_MUSIC speaker volume is muted ($effectiveMusicVolume); skipping acoustic speaker-to-mic check",
                effectiveMusicVolume > 0
            )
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
                        engine.synthesizeToFile("turn on the flashlight", null, wavFile, "diag_1")
                    }
                }
                assertTrue(synthOk && wavFile.exists())
                val pcm16k = decodeWavTo16kPcmBytes(wavFile.readBytes())

                fun playPcmAsync(): kotlinx.coroutines.Job = launch(Dispatchers.IO) {
                    val attrs = android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    val fmt = android.media.AudioFormat.Builder()
                        .setSampleRate(16_000)
                        .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                    val minB = android.media.AudioTrack.getMinBufferSize(
                        16_000,
                        android.media.AudioFormat.CHANNEL_OUT_MONO,
                        android.media.AudioFormat.ENCODING_PCM_16BIT
                    )
                    val track = android.media.AudioTrack.Builder()
                        .setAudioAttributes(attrs)
                        .setAudioFormat(fmt)
                        .setBufferSizeInBytes(minB * 2)
                        .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                        .build()
                    // Keep this acoustic diagnostic on the phone speaker even with Bluetooth connected.
                    val audioManager = context.getSystemService(android.media.AudioManager::class.java)
                    audioManager.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                        .firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                        ?.let { track.setPreferredDevice(it) }
                    try {
                        track.play()
                        delay(350L)
                        track.write(pcm16k, 0, pcm16k.size, android.media.AudioTrack.WRITE_BLOCKING)
                        delay(400L)
                    } finally {
                        runCatching { track.stop(); track.release() }
                    }
                }

                // 1. Compare AudioSources while playing TTS on speaker
                for ((label, src) in listOf(
                    "VOICE_RECOGNITION(6)" to android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    "MIC(1)" to android.media.MediaRecorder.AudioSource.MIC,
                    "UNPROCESSED(9)" to android.media.MediaRecorder.AudioSource.UNPROCESSED
                )) {
                    val fmt = android.media.AudioFormat.Builder()
                        .setSampleRate(16_000)
                        .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_IN_MONO)
                        .build()
                    val minB = android.media.AudioRecord.getMinBufferSize(
                        16_000,
                        android.media.AudioFormat.CHANNEL_IN_MONO,
                        android.media.AudioFormat.ENCODING_PCM_16BIT
                    )
                    val rec = android.media.AudioRecord.Builder()
                        .setAudioSource(src)
                        .setAudioFormat(fmt)
                        .setBufferSizeInBytes(minB * 2)
                        .build()
                    val playJob = playPcmAsync()
                    var maxAbs = 0
                    var sumSq = 0.0
                    var count = 0
                    try {
                        rec.startRecording()
                        val buf = ShortArray(512)
                        val startMs = android.os.SystemClock.elapsedRealtime()
                        while (android.os.SystemClock.elapsedRealtime() - startMs < 2200L) {
                            val r = rec.read(buf, 0, buf.size, android.media.AudioRecord.READ_BLOCKING)
                            if (r > 0) {
                                for (i in 0 until r) {
                                    val v = kotlin.math.abs(buf[i].toInt())
                                    if (v > maxAbs) maxAbs = v
                                    val n = buf[i] / 32768.0
                                    sumSq += n * n
                                    count++
                                }
                            }
                        }
                    } finally {
                        runCatching { rec.stop(); rec.release() }
                        playJob.join()
                    }
                    val rmsDb = if (count > 0 && sumSq > 0) (20.0 * kotlin.math.log10(kotlin.math.sqrt(sumSq / count))) else -90.0
                    com.friday.assistant.core.logging.SafeLog.i(
                        "MicDiag",
                        "SRC=$label maxAbs=$maxAbs rmsDb=${"%.1f".format(rmsDb)} samples=$count"
                    )
                }

                // 2. Test LiveAsrSession real mic (on-device + fallback) while speaker plays speech
                val ep = entryPoint()
                val noopWake = object : WakeWordEngine {
                    override val detections: Flow<WakeDetectionEvent> = MutableStateFlow(
                        WakeDetectionEvent("Hey Friday", 0f, 0L)
                    )
                    override suspend fun start(keyword: String, sensitivity: Float, numThreads: Int) = Unit
                    override suspend fun stop() = Unit
                }
                val liveAsr = LiveAsrSession(context, OnDeviceAsrProbe(context, noopWake), ep.audioSessionManager())
                var minRms = 999f
                var maxRms = -999f
                val playJobAsr = launch(Dispatchers.IO) {
                    delay(500L)
                    playPcmAsync().join()
                }
                val realMicStartedAt = android.os.SystemClock.elapsedRealtime()
                val realMicOutcome = liveAsr.recognizeSingleTurn(
                    localeBcp47 = "en-IN",
                    onPartialResult = { p ->
                        com.friday.assistant.core.logging.SafeLog.i("MicDiag", "REAL_MIC partial='$p'")
                    },
                    onRmsChangedDb = { db ->
                        if (db < minRms) minRms = db
                        if (db > maxRms) maxRms = db
                    }
                )
                playJobAsr.join()
                com.friday.assistant.core.logging.SafeLog.i(
                    "MicDiag",
                    "REAL_MIC outcome=$realMicOutcome rmsRange=[$minRms, $maxRms]"
                )

                assertTrue("Production live microphone path must recognize the spoken diagnostic, got=$realMicOutcome",
                    realMicOutcome.text?.lowercase()?.contains("flashlight") == true)
                assertTrue("Production live microphone path must report input levels", maxRms > -90f)
                assertTrue("Live recognition must finalize without waiting for the 30 second timeout",
                    android.os.SystemClock.elapsedRealtime() - realMicStartedAt < 12_000L)

                // 3. Test AudioRecord(MIC) -> EXTRA_AUDIO_SOURCE pipe -> AiAi
                val pipe = android.os.ParcelFileDescriptor.createPipe()
                val readFd = pipe[0]
                val writeFd = pipe[1]
                val streamingStop = java.util.concurrent.atomic.AtomicBoolean(false)
                val pipeJob = launch(Dispatchers.IO) {
                    val fmt = android.media.AudioFormat.Builder()
                        .setSampleRate(16_000)
                        .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_IN_MONO)
                        .build()
                    val minB = android.media.AudioRecord.getMinBufferSize(
                        16_000,
                        android.media.AudioFormat.CHANNEL_IN_MONO,
                        android.media.AudioFormat.ENCODING_PCM_16BIT
                    )
                    val rec = android.media.AudioRecord.Builder()
                        .setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
                        .setAudioFormat(fmt)
                        .setBufferSizeInBytes(minB * 4)
                        .build()
                    try {
                        rec.startRecording()
                        android.os.ParcelFileDescriptor.AutoCloseOutputStream(writeFd).use { out ->
                            val buf = ByteArray(640)
                            val startMs = android.os.SystemClock.elapsedRealtime()
                            while (!streamingStop.get() && android.os.SystemClock.elapsedRealtime() - startMs < 5_000L) {
                                val r = rec.read(buf, 0, buf.size, android.media.AudioRecord.READ_BLOCKING)
                                if (r > 0) {
                                    out.write(buf, 0, r)
                                    out.flush()
                                }
                            }
                        }
                    } finally {
                        runCatching { rec.stop(); rec.release() }
                        runCatching { readFd.close() }
                    }
                }
                val playPipeJob = launch(Dispatchers.IO) {
                    delay(400L)
                    playPcmAsync().join()
                    delay(1200L)
                    streamingStop.set(true)
                }
                val pipeOutcome = liveAsr.recognizeFromPcmPipeForTest(
                    localeBcp47 = "en-IN",
                    audioSourcePipe = readFd,
                    forceSystemRecognizer = false
                )
                streamingStop.set(true)
                playPipeJob.join()
                pipeJob.join()
                liveAsr.cancel()
                com.friday.assistant.core.logging.SafeLog.i("MicDiag", "MIC_PIPE outcome=$pipeOutcome")
            } finally {
                if (adjustedVolume) {
                    runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, previousMusicVolume, 0) }
                }
                wavFile.delete()
                engine.shutdown()
            }
        }
    }

    @Test
    fun atomicWakeRecognizesQuietSpeechUsingOnDeviceAsr() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ready = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val tts = android.speech.tts.TextToSpeech(context) {
            ready.complete(it == android.speech.tts.TextToSpeech.SUCCESS)
        }
        val noopWake = object : WakeWordEngine {
            override val detections: Flow<WakeDetectionEvent> = kotlinx.coroutines.flow.emptyFlow()
            override suspend fun start(keyword: String, sensitivity: Float, numThreads: Int) = Unit
            override suspend fun stop() = Unit
        }
        val asr = LiveAsrSession(context, OnDeviceAsrProbe(context, noopWake))
        try {
            assertTrue(withTimeout(10_000L) { ready.await() })
            tts.language = java.util.Locale.forLanguageTag("en-IN")
            for ((phrase, inputScale) in listOf("Atomic" to 0.12f, "Atomic" to 1f, "Hello world" to 0.12f)) {
                val file = File(context.cacheDir, "atomic_wake_test.wav")
                val synthesized = kotlinx.coroutines.CompletableDeferred<Boolean>()
                tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) { synthesized.complete(true) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { synthesized.complete(false) }
                })
                assertEquals(android.speech.tts.TextToSpeech.SUCCESS,
                    tts.synthesizeToFile(phrase, null, file, phrase))
                assertTrue(withTimeout(10_000L) { synthesized.await() })
                val pcm = decodeWavTo16kPcmBytes(file.readBytes())
                val pipe = android.os.ParcelFileDescriptor.createPipe()
                val captureComplete = java.util.concurrent.atomic.AtomicBoolean(false)
                val writer = launch(Dispatchers.IO) {
                    val gain = com.friday.assistant.core.audio.SpeechInputGain()
                    try {
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
                        var offset = 0
                        while (offset < pcm.size) {
                            val length = minOf(640, pcm.size - offset)
                            val samples = FloatArray(length / 2) { index ->
                                val pos = offset + index * 2
                                val sample = ((pcm[pos].toInt() and 255) or (pcm[pos + 1].toInt() shl 8)).toShort()
                                sample / 32768f * inputScale
                            }
                            gain.apply(samples)
                            val chunk = ByteArray(length)
                            for (index in samples.indices) {
                                val sample = (samples[index] * 32768).toInt().coerceIn(-32768, 32767)
                                chunk[index * 2] = sample.toByte()
                                chunk[index * 2 + 1] = (sample shr 8).toByte()
                            }
                            output.write(chunk)
                            offset += length
                            delay(20L)
                        }
                        repeat(50) { output.write(ByteArray(640)); delay(20L) }
                    }
                    } catch (error: java.io.IOException) {
                        if (!captureComplete.get()) throw error
                    }
                }
                try {
                    val result = withTimeout(12_000L) {
                        asr.recognizeFromPcmPipeForTest("en-IN", pipe[0])
                    }
                    assertTrue("Wake audio must use on-device ASR", result.usedOnDevice)
                    val command = com.friday.assistant.wake.WakeKeywords.commandAfterWake("Atomic", result.text.orEmpty())
                    if (phrase == "Hello world") assertTrue("Unrelated speech must not wake", command == null)
                    else assertTrue("'$phrase' at input scale $inputScale must wake; transcript=${result.text}", command != null)
                } finally {
                    captureComplete.set(true)
                    pipe[0].close()
                    runCatching { pipe[1].close() }
                    writer.cancel()
                    writer.join()
                    file.delete()
                }
            }
        } finally {
            asr.cancel()
            tts.shutdown()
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
