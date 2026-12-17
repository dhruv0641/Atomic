package com.friday.assistant

import android.content.Context
import android.media.AudioManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.crypto.KeystoreCryptoManager
import com.friday.assistant.core.metrics.LatencyStage
import com.friday.assistant.core.metrics.LatencyTracker
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.providers.FailoverProviderCoordinator
import com.friday.assistant.providers.SessionResumptionStore
import com.friday.assistant.settings.EncryptedKeyVault
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolPreparationResult
import com.friday.assistant.tools.ToolRegistry
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.core.AlarmTimerTool
import com.friday.assistant.tools.core.CalendarTool
import com.friday.assistant.tools.core.ContactsLookupHelper
import com.friday.assistant.tools.core.MediaControlTool
import com.friday.assistant.tools.core.NavigationTool
import com.friday.assistant.tools.core.OpenAppTool
import com.friday.assistant.tools.core.ReminderTool
import com.friday.assistant.tools.core.SendSmsTool
import com.friday.assistant.tools.core.TorchTool
import com.friday.assistant.tools.core.VolumeTool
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
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class Phase3ToolsAndConfirmationInstrumentedTest {

    private val servers = mutableListOf<MockWebServer>()

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.shutdown() } }
    }

    @Test
    fun coreToolsTorchVolumeAndReminderWorkOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        // 1. Torch toggle on -> off + verify
        val torch = TorchTool(context)
        val onRes = torch.execute(buildJsonObject { put("action", "on") })
        assertTrue("Torch on failed: ${onRes.spokenSummary}", onRes.success)
        delay(120L)
        assertTrue(torch.verify(onRes).verified)

        val offRes = torch.execute(buildJsonObject { put("action", "off") })
        assertTrue("Torch off failed: ${offRes.spokenSummary}", offRes.success)
        delay(120L)
        assertTrue(torch.verify(offRes).verified)

        // 2. Volume read + restore
        val am = context.getSystemService(AudioManager::class.java)
        val origVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val volTool = VolumeTool(context)
        val volRes = volTool.execute(buildJsonObject { put("action", "get"); put("stream", "media") })
        assertTrue(volRes.success)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, origVol, 0)

        // 3. Reminder scheduling
        val reminder = ReminderTool(context)
        val remRes = reminder.execute(buildJsonObject {
            put("title", "Phase 3 verification check")
            put("delay_minutes", 30)
        })
        assertTrue(remRes.success)
    }

    @Test
    fun fastPathRunsOfflineAndConfirmationGateBlocksOrApprovesHighRiskTools() = runBlocking {
        withTimeout(30_000L) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val testDir = File(context.noBackupFilesDir, "p3_ctrl_${System.nanoTime()}").apply { mkdirs() }
            val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .build()
            val tts = TtsSpeechEngine(context)
            val vad = SherpaSileroVad(context)

            try {
                val settingsRepo = SettingsRepository(
                    PreferenceDataStoreFactory.create(scope = repoScope) { File(testDir, "settings.preferences_pb") }
                )
                val vault = EncryptedKeyVault(File(testDir, "keys.enc"), KeystoreCryptoManager())
                val audit = RecordingAudit()
                val providerRepo = ProviderRepository(
                    PreferenceDataStoreFactory.create(scope = repoScope) { File(testDir, "providers.preferences_pb") },
                    vault,
                    audit
                )
                val latency = LatencyTracker()

                val callExecutions = AtomicInteger(0)
                val spyCallTool = object : FridayTool {
                    override val name: String = "place_call"
                    override val description: String = "Spy call tool"
                    override val jsonSchema: JsonObject = buildJsonObject { put("type", "object") }
                    override val riskLevel: RiskLevel = RiskLevel.HIGH
                    override val actionCategory: ActionCategory = ActionCategory.CALL
                    override val requiredPermissions: List<String> = emptyList()
                    override val timeoutMs: Long = 5_000L

                    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
                        val num = args["phone_number"]?.toString()?.trim('"') ?: "+919999999999"
                        return ToolPreparationResult(
                            readyToConfirmOrExecute = true,
                            resolvedArgs = args,
                            confirmationSummary = "Call $num",
                            readBackPrompt = "Call $num?"
                        )
                    }

                    override suspend fun execute(args: JsonObject): ToolExecutionResult {
                        callExecutions.incrementAndGet()
                        return ToolExecutionResult(true, """{"success":true}""", "Calling test number.")
                    }

                    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
                        ToolVerificationResult(true, "Verified")
                }

                val registry = buildRegistry(context, spyCallTool)
                val controller = VoiceConversationController(
                    context = context,
                    coordinator = FailoverProviderCoordinator(providerRepo, client, SessionResumptionStore(), audit),
                    settingsRepository = settingsRepo,
                    providerRepository = providerRepo,
                    sileroVad = vad,
                    liveAsrSession = LiveAsrSession(context, OnDeviceAsrProbe(context, NoopWakeEngine)),
                    ttsSpeechEngine = tts,
                    toolRegistry = registry,
                    latencyTracker = latency,
                    auditLogger = audit,
                    wakeWordEngine = NoopWakeEngine
                )

                // A. Fast Path with ZERO configured providers (offline, 0 cloud calls)
                controller.sendTextPrompt("turn off flashlight")
                while (controller.uiState.value.messages.none { !it.isUser && it.text.contains("Flashlight turned off") }) {
                    delay(40L)
                }
                assertTrue(
                    "Fast path should record local action latency",
                    (latency.summary(LatencyStage.END_OF_SPEECH_TO_LOCAL_ACTION)?.count ?: 0) >= 1
                )

                // B. High-risk CALL via Fast Path -> Cancel must prevent execution
                controller.sendTextPrompt("call +919999999999")
                while (controller.uiState.value.pendingConfirmation == null) {
                    delay(30L)
                }
                assertEquals(VoiceState.AWAITING_CONFIRMATION, controller.uiState.value.voiceState)
                controller.cancelPendingAction()
                while (controller.uiState.value.pendingConfirmation != null ||
                    controller.uiState.value.voiceState != VoiceState.IDLE
                ) {
                    delay(30L)
                }
                assertEquals("Cancelled call must not execute", 0, callExecutions.get())
                assertTrue(audit.events.any { it.category == "CONFIRMATION" && it.outcome == "REJECTED" })

                // C. High-risk CALL via Fast Path -> Explicit ON_SCREEN_BUTTON Confirm executes once
                controller.sendTextPrompt("call +919999999999")
                while (controller.uiState.value.pendingConfirmation == null) {
                    delay(30L)
                }
                controller.confirmPendingAction()
                while (controller.uiState.value.pendingConfirmation != null ||
                    controller.uiState.value.messages.none { !it.isUser && it.text.contains("Calling test number") }
                ) {
                    delay(30L)
                }
                assertEquals("Confirmed call must execute once", 1, callExecutions.get())

                // D. Cloud Path ToolCallRequested loop (Gemini Live loopback)
                var toolResponseReceived = false
                val geminiServer = MockWebServer().also { it.start(); servers += it }
                geminiServer.enqueue(
                    MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            when {
                                text.contains("\"setup\"") -> webSocket.send("""{"setupComplete":{}}""")
                                text.contains("Check flash") -> {
                                    webSocket.send(
                                        """{"toolCall":{"functionCalls":[{"id":"fc_torch_1","name":"set_torch","args":{"action":"off"}}]}}"""
                                    )
                                }
                                text.contains("\"toolResponse\"") && text.contains("fc_torch_1") -> {
                                    toolResponseReceived = true
                                    webSocket.send(
                                        """{"serverContent":{"outputTranscription":{"text":"Flashlight is off."},"turnComplete":true}}"""
                                    )
                                }
                            }
                        }
                    })
                )

                providerRepo.saveProvider(
                    ProviderConfig(
                        id = "g_p3",
                        name = "Gemini P3",
                        type = ProviderType.GEMINI_LIVE,
                        baseUrl = "ws://127.0.0.1:${geminiServer.port}/ws",
                        model = "gemini-4-live",
                        priority = 1,
                        timeoutMs = 5_000L
                    ),
                    "AIzaSyPhase3ToolLoopKey12345"
                )

                controller.sendTextPrompt("Check flash status please")
                while (controller.uiState.value.messages.none { !it.isUser && it.text.contains("Flashlight is off") }) {
                    delay(40L)
                }
                assertTrue("Cloud toolResponse must be sent back to provider", toolResponseReceived)
                controller.endSession()
            } finally {
                tts.shutdown()
                repoScope.cancel()
                testDir.deleteRecursively()
            }
        }
    }

    private fun buildRegistry(context: Context, callToolOverride: FridayTool): ToolRegistry {
        val contacts = ContactsLookupHelper(context)
        return ToolRegistry(
            setOf(
                TorchTool(context),
                VolumeTool(context),
                MediaControlTool(context),
                AlarmTimerTool(context),
                OpenAppTool(context),
                NavigationTool(context),
                callToolOverride,
                SendSmsTool(context, contacts),
                CalendarTool(context),
                ReminderTool(context)
            )
        ).also { reg ->
            assertFalse(reg.findTool("set_torch") == null)
            assertEquals(10, reg.allTools().size)
        }
    }

    private object NoopWakeEngine : WakeWordEngine {
        override val detections: Flow<WakeDetectionEvent> = emptyFlow()
        override suspend fun start(keyword: String, sensitivity: Float, numThreads: Int) = Unit
        override suspend fun stop() = Unit
    }

    private class RecordingAudit : AuditLogger {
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
}
