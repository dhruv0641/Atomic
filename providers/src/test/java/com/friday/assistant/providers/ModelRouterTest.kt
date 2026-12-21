package com.friday.assistant.providers

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.friday.assistant.core.audit.AuditEvent
import com.friday.assistant.core.audit.AuditLogger
import com.friday.assistant.core.crypto.SecretCipher
import com.friday.assistant.settings.EncryptedKeyVault
import com.friday.assistant.settings.FridaySettings
import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderRepository
import com.friday.assistant.settings.ProviderType
import com.friday.assistant.settings.RouteBudgetConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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
import java.util.concurrent.TimeUnit

class ModelRouterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val servers = mutableListOf<MockWebServer>()

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.shutdown() } }
    }

    private fun createRouterDeps(): Triple<ProviderRepository, ModelRouter, CoroutineScope> {
        val dir = tempFolder.newFolder()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cipher = object : SecretCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray = plaintext
            override fun decrypt(ciphertextWithIv: ByteArray): ByteArray = ciphertextWithIv
        }
        val audit = object : AuditLogger {
            private val flow = MutableStateFlow<List<AuditEvent>>(emptyList())
            override fun observeRecent(limit: Int): Flow<List<AuditEvent>> = flow
            override suspend fun log(event: AuditEvent) = Unit
            override suspend fun clearAll() = Unit
        }
        val repo = ProviderRepository(
            PreferenceDataStoreFactory.create(scope = scope) { File(dir, "providers.preferences_pb") },
            EncryptedKeyVault(File(dir, "keys.enc"), cipher),
            audit
        )
        return Triple(repo, ModelRouter(repo), scope)
    }

    @Test
    fun `reserves estimated request cost before dispatch without exceeding the cap`() {
        val (_, router, scope) = createRouterDeps()
        try {
            val budget = RouteBudgetConfig(dailySpendCapUsd = 0.10, monthlySpendCapUsd = 1.0)
            assertTrue(router.reserveEstimatedCost(0.05, budget))
            assertTrue(router.reserveEstimatedCost(0.05, budget))
            assertFalse(router.reserveEstimatedCost(0.05, budget))
            assertEquals(0.10, router.currentUsageSnapshot().dailyCostUsd, 0.00001)
        } finally { scope.cancel() }
    }

    @Test
    fun `enforces strict privacy boundary, spending caps, capability matching, and circuit breakers`() {
        val (_, router, scope) = createRouterDeps()
        try {
            val restProvider = ProviderConfig(
                id = "p_rest",
                name = "Text Provider",
                type = ProviderType.GEMINI_TEXT,
                baseUrl = "https://example.invalid/v1beta/openai/",
                model = "gemini-2.5-flash",
                priority = 1
            )
            val liveProvider = ProviderConfig(
                id = "p_live",
                name = "Live Provider",
                type = ProviderType.GEMINI_LIVE,
                baseUrl = "wss://example.invalid/ws",
                model = "gemini-live-1",
                priority = 2
            )

            // 1. Strict privacy boundary blocks cloud even with enabled providers
            val privateDecision = router.selectRouteFromProviders(
                request = RouteSelectionRequest(route = ModelRoute.COMPLEX_REASONING),
                settings = FridaySettings(privateMode = true),
                availableProviders = listOf(restProvider, liveProvider)
            )
            assertTrue(privateDecision is RouteSelectionDecision.Blocked)

            // Local-capable route in Private Mode resolves strictly locally
            val localAsr = router.selectRouteFromProviders(
                request = RouteSelectionRequest(route = ModelRoute.ASR),
                settings = FridaySettings(privateMode = true),
                availableProviders = listOf(restProvider)
            )
            assertTrue(localAsr is RouteSelectionDecision.LocalSelected)

            // 2. Capability matching: REALTIME_VOICE rejects GEMINI_TEXT and picks GEMINI_LIVE
            val voiceDecision = router.selectRouteFromProviders(
                request = RouteSelectionRequest(route = ModelRoute.REALTIME_VOICE),
                settings = FridaySettings(),
                availableProviders = listOf(restProvider, liveProvider)
            )
            assertTrue(voiceDecision is RouteSelectionDecision.CloudSelected)
            assertEquals("p_live", (voiceDecision as RouteSelectionDecision.CloudSelected).candidates.single().id)

            // 3. Circuit breaker: 3 failures -> OPEN -> 30s cooldown -> HALF_OPEN -> success -> CLOSED
            val t0 = 10_000L
            router.recordFailure("p_rest", "503", t0)
            router.recordFailure("p_rest", "503", t0 + 100L)
            val opened = router.recordFailure("p_rest", "503", t0 + 200L)
            assertEquals(CircuitState.OPEN, opened.circuitState)

            val afterOpen = router.selectRouteFromProviders(
                request = RouteSelectionRequest(route = ModelRoute.GENERAL_CONVERSATION),
                settings = FridaySettings(),
                availableProviders = listOf(restProvider),
                nowMs = t0 + 1_000L
            )
            assertTrue(afterOpen is RouteSelectionDecision.Blocked)

            val halfOpenHealth = router.getHealth("p_rest", nowMs = t0 + 200L + ModelRouter.CIRCUIT_COOLDOWN_MS)
            assertEquals(CircuitState.HALF_OPEN, halfOpenHealth.circuitState)
            router.recordSuccess("p_rest", 120L)
            assertEquals(CircuitState.CLOSED, router.getHealth("p_rest").circuitState)

            // 4. Daily spend cap blocks further cloud calls
            router.recordUsage(inputTokens = 1000, outputTokens = 500, estimatedCostUsd = 2.50)
            val budgetSettings = FridaySettings(
                routeBudget = RouteBudgetConfig(dailySpendCapUsd = 2.0, monthlySpendCapUsd = 20.0)
            )
            val overBudget = router.selectRouteFromProviders(
                request = RouteSelectionRequest(route = ModelRoute.GENERAL_CONVERSATION),
                settings = budgetSettings,
                availableProviders = listOf(restProvider)
            )
            assertTrue(overBudget is RouteSelectionDecision.Blocked)
            assertTrue(overBudget.reason.contains("Daily spending cap"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `testProviderForRoute verifies capability before network probe`() = runBlocking {
        val (repo, router, scope) = createRouterDeps()
        val server = MockWebServer().also { it.start(); servers += it }
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))

        val client = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
        val tester = ProviderConnectionTester(repo, client)

        try {
            val textOnly = ProviderConfig(
                id = "t_rest",
                name = "TextOnly",
                type = ProviderType.OPENAI_COMPATIBLE_TEXT,
                baseUrl = server.url("/v1/").toString(),
                model = "gpt-4.1-mini"
            )

            // Rejects REALTIME_VOICE without firing HTTP request
            val invalidRoute = tester.testProviderForRoute(
                config = textOnly,
                route = ModelRoute.REALTIME_VOICE,
                modelRouter = router,
                apiKeyOverride = "sk-test-123456"
            )
            assertFalse(invalidRoute.success)
            assertEquals(0, server.requestCount)

            // Accepts TOOL_CALLING and hits MockWebServer
            val validRoute = tester.testProviderForRoute(
                config = textOnly,
                route = ModelRoute.TOOL_CALLING,
                modelRouter = router,
                apiKeyOverride = "sk-test-123456"
            )
            assertTrue(validRoute.success)
            assertEquals(1, server.requestCount)
            assertEquals(CircuitState.CLOSED, router.getHealth("t_rest").circuitState)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `routes private and offline reasoning to loaded local inference backend`() {
        val (repo, _, scope) = createRouterDeps()
        try {
            val fakeLocal = object : com.friday.assistant.core.intelligence.LocalInferenceBackend {
                override val backendName = "litert-lm"
                override val isLoaded = true
                override val loadedModelPath = "/data/local/qwen3.litertlm"
                override val activeBackendType = com.friday.assistant.core.intelligence.LocalBackendType.GPU
                override suspend fun load(
                    modelPath: String,
                    backend: com.friday.assistant.core.intelligence.LocalBackendType,
                    cacheDir: String
                ) = Result.success(Unit)
                override suspend fun generate(
                    prompt: String,
                    systemInstruction: String,
                    maxOutputTokens: Int
                ) = com.friday.assistant.core.intelligence.LocalInferenceResult.Success("ok", 10L, 20L, 1)
                override suspend fun unload() = Unit
                override fun close() = Unit
            }
            val router = ModelRouter(repo, fakeLocal)

            val privateReasoning = router.selectRouteFromProviders(
                request = RouteSelectionRequest(route = ModelRoute.COMPLEX_REASONING),
                settings = FridaySettings(privateMode = true),
                availableProviders = emptyList()
            )
            assertTrue(privateReasoning is RouteSelectionDecision.LocalSelected)
            assertEquals("litert-lm:gpu", (privateReasoning as RouteSelectionDecision.LocalSelected).runtimeLabel)

            val offlineChat = router.selectRouteFromProviders(
                request = RouteSelectionRequest(route = ModelRoute.GENERAL_CONVERSATION, offlineOnly = true),
                settings = FridaySettings(),
                availableProviders = emptyList()
            )
            assertTrue(offlineChat is RouteSelectionDecision.LocalSelected)
            assertEquals("litert-lm:gpu", (offlineChat as RouteSelectionDecision.LocalSelected).runtimeLabel)
        } finally {
            scope.cancel()
        }
    }
}
