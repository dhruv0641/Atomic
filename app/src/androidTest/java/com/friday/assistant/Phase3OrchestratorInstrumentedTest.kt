package com.friday.assistant

import android.media.AudioManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.audio.AudioSessionManager
import com.friday.assistant.core.crypto.KeystoreCryptoManager
import com.friday.assistant.core.memory.NoOpMemoryStore
import com.friday.assistant.core.metrics.LatencyTracker
import com.friday.assistant.core.orchestration.AgentTask
import com.friday.assistant.core.orchestration.StepStatus
import com.friday.assistant.core.orchestration.TaskStatus
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.AuthorizationDecision
import com.friday.assistant.core.safety.AuthorizationEngine
import com.friday.assistant.core.safety.BiometricAuthOutcome
import com.friday.assistant.core.safety.ConfirmationSource
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.providers.FailoverProviderCoordinator
import com.friday.assistant.providers.ModelRouter
import com.friday.assistant.providers.SessionResumptionStore
import com.friday.assistant.settings.EncryptedKeyVault
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.system.AndroidBiometricAuthorizer
import com.friday.assistant.tools.CapabilityRegistry
import com.friday.assistant.tools.ObservationEngine
import com.friday.assistant.tools.ResultVerifier
import com.friday.assistant.tools.ToolRegistry
import com.friday.assistant.tools.core.TorchTool
import com.friday.assistant.tools.core.VolumeTool
import com.friday.assistant.tools.router.IntentLayer
import com.friday.assistant.tools.router.IntentRouter
import com.friday.assistant.voice.ConversationOrchestrator
import com.friday.assistant.voice.LiveAsrSession
import com.friday.assistant.voice.OnDeviceAsrProbe
import com.friday.assistant.voice.RecoveryCoordinator
import com.friday.assistant.voice.TaskExecutor
import com.friday.assistant.voice.TaskPlanner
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class Phase3OrchestratorInstrumentedTest {

    private val servers = mutableListOf<MockWebServer>()

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.shutdown() } }
    }

    @Test
    fun orchestratorExecutesChainedOfflineToolsEnforcesPrivateModeAndBiometricFailClosed() = runBlocking {
        withTimeout(30_000L) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val testDir = File(context.noBackupFilesDir, "p3_orch_${System.nanoTime()}").apply { mkdirs() }
            val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val am = context.getSystemService(AudioManager::class.java)
            val origVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val tts = TtsSpeechEngine(context)
            val vad = SherpaSileroVad(context)
            val client = OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .build()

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

                val registry = ToolRegistry(setOf(TorchTool(context), VolumeTool(context)))
                val capReg = CapabilityRegistry(context, registry)
                val intentRouter = IntentRouter(capReg)
                val authEngine = AuthorizationEngine()
                val obsEngine = ObservationEngine()
                val verifier = ResultVerifier()
                val planner = TaskPlanner(capReg)
                val recovery = RecoveryCoordinator(authEngine, capReg, verifier)
                val executor = TaskExecutor(capReg, authEngine, obsEngine, verifier, recovery, planner, audit)
                val modelRouter = ModelRouter(providerRepo)
                val orchestrator = ConversationOrchestrator(
                    intentRouter = intentRouter,
                    capabilityRegistry = capReg,
                    taskPlanner = planner,
                    taskExecutor = executor,
                    recoveryCoordinator = recovery,
                    authorizationEngine = authEngine,
                    modelRouter = modelRouter,
                    auditLogger = audit
                )

                val controller = VoiceConversationController(
                    context = context,
                    coordinator = FailoverProviderCoordinator(providerRepo, client, SessionResumptionStore(), audit),
                    settingsRepository = settingsRepo,
                    providerRepository = providerRepo,
                    sileroVad = vad,
                    liveAsrSession = LiveAsrSession(context, OnDeviceAsrProbe(context, NoopWakeEngine)),
                    ttsSpeechEngine = tts,
                    toolRegistry = registry,
                    latencyTracker = LatencyTracker(),
                    auditLogger = audit,
                    wakeWordEngine = NoopWakeEngine,
                    memoryStore = NoOpMemoryStore,
                    audioSessionManager = AudioSessionManager(),
                    conversationOrchestrator = orchestrator
                )

                // 1. Chained deterministic offline execution (Torch on + media volume set) with 0 cloud providers
                controller.sendTextPrompt("turn on flashlight and set media volume to 40%")
                while (controller.activeTask.value?.status != TaskStatus.COMPLETED) {
                    delay(40L)
                }
                val completedTask = controller.activeTask.value!!
                assertEquals(2, completedTask.steps.size)
                assertTrue(completedTask.steps.all { it.status == StepStatus.COMPLETED })
                assertEquals(IntentLayer.LAYER_2_LOCAL_DETERMINISTIC, controller.lastRouteDecision.value?.layer)

                // 2. Layer 3 semantic polite phrasing offline
                controller.sendTextPrompt("Could you please turn off the flashlight for me?")
                while (controller.activeTask.value?.id == completedTask.id ||
                    controller.activeTask.value?.status != TaskStatus.COMPLETED
                ) {
                    delay(40L)
                }
                assertEquals(IntentLayer.LAYER_3_LOCAL_SEMANTIC, controller.lastRouteDecision.value?.layer)

                // 3. Private mode strictly blocks complex reasoning cloud requests (0 requests hit server)
                val cloudServer = MockWebServer().also { it.start(); servers += it }
                cloudServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"Should not run"}}]}"""))
                providerRepo.saveProvider(
                    ProviderConfig(
                        id = "p3_cloud_block",
                        name = "CloudBlockCheck",
                        type = ProviderType.OPENAI_COMPATIBLE_TEXT,
                        baseUrl = cloudServer.url("/v1/").toString(),
                        model = "gpt-4.1-mini",
                        priority = 1
                    ),
                    "sk-Phase3PrivateBlock123456"
                )
                settingsRepo.update { it.copy(privateMode = true) }

                controller.sendTextPrompt("Explain quantum computing trade-offs in detail")
                while (controller.uiState.value.messages.none { !it.isUser && it.text.contains("Privacy boundary", ignoreCase = true) }) {
                    delay(40L)
                }
                assertEquals("Private mode must send 0 cloud requests", 0, cloudServer.requestCount)
                assertTrue(audit.events.any { it.category == "PRIVACY_OR_BUDGET" && it.outcome == "BLOCKED" })

                // 4. Emergency stop clears active task approvals and returns to IDLE
                val pendingTask = AgentTask(
                    id = "task-estop",
                    goal = "Pending test",
                    status = TaskStatus.RUNNING,
                    steps = listOf(
                        com.friday.assistant.core.orchestration.TaskStep(
                            id = "s1",
                            capability = "send_sms",
                            arguments = buildJsonObject { put("message", "test") },
                            actionCategory = ActionCategory.SEND_MESSAGE,
                            risk = RiskLevel.HIGH
                        )
                    )
                )
                // The preceding privacy transition correctly invalidated approvals.
                // Begin a fresh authorization epoch for this independent stop scenario.
                authEngine.resetEmergencyStop()
                val binding = authEngine.createBinding(
                    taskId = pendingTask.id,
                    taskRevision = 1L,
                    stepId = "s1",
                    capabilityId = "send_sms",
                    actionCategory = ActionCategory.SEND_MESSAGE,
                    riskLevel = RiskLevel.HIGH,
                    args = buildJsonObject { put("message", "test") },
                    summary = "Test SMS"
                )
                val approved = authEngine.authorize(binding, ConfirmationSource.ON_SCREEN_BUTTON, true, false)
                assertTrue(approved is AuthorizationDecision.Approved)
                assertEquals(1, authEngine.activeTokenCount())

                controller.sendTextPrompt("emergency stop")
                while (controller.uiState.value.voiceState != VoiceState.IDLE || authEngine.activeTokenCount() > 0) {
                    delay(30L)
                }
                assertEquals(0, authEngine.activeTokenCount())
                assertTrue(audit.events.any { it.action == "EMERGENCY_STOP" })

                // 5. AndroidBiometricAuthorizer fails closed safely when no foreground Activity is resumed
                val bio = AndroidBiometricAuthorizer(context)
                val bioResult = bio.authenticate("Confirm action", "Test subtitle")
                assertTrue(bioResult is BiometricAuthOutcome.Unavailable)
                assertNotNull(bioResult)

                controller.endSession()
            } finally {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, origVol, 0)
                runCatching { TorchTool(context).execute(buildJsonObject { put("action", "off") }) }
                tts.shutdown()
                repoScope.cancel()
                testDir.deleteRecursively()
            }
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
