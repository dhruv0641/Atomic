package com.friday.assistant.providers

import com.friday.assistant.settings.ProviderConfig
import com.friday.assistant.settings.ProviderType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class OpenAiCompatibleTextProviderTest {

    private val json = Json { ignoreUnknownKeys = true }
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

    private fun testConfig(baseUrl: String): ProviderConfig = ProviderConfig(
        id = "gemini-compat",
        name = "Gemini OpenAI Compat",
        type = ProviderType.OPENAI_COMPATIBLE_TEXT,
        baseUrl = baseUrl,
        model = "gemini-2.5-flash",
        enabled = true,
        priority = 0,
        timeoutMs = 10_000L
    )

    @Test
    fun `streaming text plus parallel tool calls combines assistant message preserves extra_content and batches tool results`() = runBlocking {
        withTimeout(15_000L) {
            val server = newServer()
            val sseTurn1 = listOf(
                """data: {"choices":[{"delta":{"role":"assistant","content":"Checking ","reasoning_content":"need two tools"}}]}""",
                """data: {"choices":[{"delta":{"content":"both now."}}]}""",
                """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_a","type":"function","extra_content":{"google":{"thought_signature":"sig_alpha_123"}},"function":{"name":"get_weather","arguments":"{\"city\":"}}]}}]}""",
                """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"Ahmedabad\"}"}}]}}]}""",
                """data: {"choices":[{"delta":{"tool_calls":[{"index":1,"id":"call_b","type":"function","extra_content":{"google":{"thought_signature":"sig_beta_456"}},"function":{"name":"get_time","arguments":"{}"}}]}}]}""",
                "data: [DONE]"
            ).joinToString(separator = "\n\n", postfix = "\n\n")

            val sseTurn2 = listOf(
                """data: {"choices":[{"delta":{"role":"assistant","content":"It is sunny and 9 AM."}}]}""",
                "data: [DONE]"
            ).joinToString(separator = "\n\n", postfix = "\n\n")

            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(sseTurn1)
            )
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(sseTurn2)
            )

            val provider = OpenAiCompatibleTextProvider(
                config = testConfig(server.url("/v1").toString()),
                apiKey = "AIzaSyTestFakeKey123",
                okHttpClient = testClient()
            )

            val events = CopyOnWriteArrayList<ProviderEvent>()
            val connected = CompletableDeferred<Unit>()
            val twoToolCallsSeen = CompletableDeferred<List<ProviderEvent.ToolCallRequested>>()
            val finalAssistantTurnSeen = CompletableDeferred<Unit>()
            var turnCompletions = 0

            val collectorJob = launch {
                provider.connect(
                    LiveSessionOptions(
                        model = "gemini-2.5-flash",
                        systemInstruction = "Be helpful.",
                        voiceName = "Default",
                        languageBcp47 = "en-IN",
                        tools = listOf(
                            ToolDeclaration(
                                name = "get_weather",
                                description = "Weather",
                                parametersSchema = buildJsonObject { put("type", "object") }
                            ),
                            ToolDeclaration(
                                name = "get_time",
                                description = "Time",
                                parametersSchema = buildJsonObject { put("type", "object") }
                            )
                        )
                    )
                ).takeWhile { it !is ProviderEvent.Disconnected }.collect { ev ->
                    events += ev
                    if (ev is ProviderEvent.Connected && !connected.isCompleted) {
                        connected.complete(Unit)
                    }
                    if (ev is ProviderEvent.ToolCallRequested) {
                        val collected = events.filterIsInstance<ProviderEvent.ToolCallRequested>()
                        if (collected.size == 2 && !twoToolCallsSeen.isCompleted) {
                            twoToolCallsSeen.complete(collected)
                        }
                    }
                    if (ev is ProviderEvent.TurnCompleted) {
                        turnCompletions += 1
                        if (turnCompletions == 2 && !finalAssistantTurnSeen.isCompleted) {
                            finalAssistantTurnSeen.complete(Unit)
                        }
                    }
                }
            }

            connected.await()
            provider.sendUserText("Weather and time please")
            val requested = twoToolCallsSeen.await()
            assertEquals(listOf("call_a", "call_b"), requested.map { it.callId })
            assertEquals(1, server.requestCount)

            // Submit second tool first, then first tool; no second HTTP request until both finish.
            provider.sendToolResult("call_b", """{"time":"09:00"}""")
            assertEquals(1, server.requestCount)

            provider.sendToolResult("call_a", """{"weather":"sunny"}""")
            finalAssistantTurnSeen.await()
            assertEquals(2, server.requestCount)

            val req1 = server.takeRequest()
            val req2 = server.takeRequest()
            assertNotNull(req1)

            val req2Body = json.parseToJsonElement(req2.body.readUtf8()).jsonObject
            val msgs = req2Body["messages"]!!.jsonArray
            // Expected roles: system, user, single combined assistant, tool(call_b), tool(call_a)
            assertEquals(
                listOf("system", "user", "assistant", "tool", "tool"),
                msgs.map { it.jsonObject["role"]!!.jsonPrimitive.content }
            )

            val assistantMsg = msgs[2].jsonObject
            assertEquals("Checking both now.", assistantMsg["content"]!!.jsonPrimitive.content)
            assertEquals("need two tools", assistantMsg["reasoning_content"]!!.jsonPrimitive.content)

            val toolCalls = assistantMsg["tool_calls"]!!.jsonArray
            assertEquals(2, toolCalls.size)
            assertEquals(
                "sig_alpha_123",
                toolCalls[0].jsonObject["extra_content"]!!.jsonObject["google"]!!.jsonObject["thought_signature"]!!.jsonPrimitive.content
            )
            assertEquals(
                "sig_beta_456",
                toolCalls[1].jsonObject["extra_content"]!!.jsonObject["google"]!!.jsonObject["thought_signature"]!!.jsonPrimitive.content
            )

            provider.disconnect()
            collectorJob.join()
        }
    }

    @Test
    fun `non streaming response preserves assistant message metadata and omits unprovided signatures`() = runBlocking {
        withTimeout(15_000L) {
            val server = newServer()
            val nonStreamTurn1 = """
                {
                  "choices": [
                    {
                      "message": {
                        "role": "assistant",
                        "content": "Calling tool.",
                        "extra_content": {"provider_opaque": "msg_sig_1"},
                        "tool_calls": [
                          {
                            "id": "call_ns_1",
                            "type": "function",
                            "function": {
                              "name": "ping",
                              "arguments": "{\"target\":\"phone\"}"
                            }
                          }
                        ]
                      }
                    }
                  ]
                }
            """.trimIndent()
            val nonStreamTurn2 = """
                {
                  "choices": [
                    {
                      "message": {
                        "role": "assistant",
                        "content": "Done."
                      }
                    }
                  ]
                }
            """.trimIndent()

            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody(nonStreamTurn1)
            )
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody(nonStreamTurn2)
            )

            val provider = OpenAiCompatibleTextProvider(
                config = testConfig(server.url("/v1/chat/completions").toString()),
                apiKey = "secret-key-xyz",
                okHttpClient = testClient()
            )

            val connected = CompletableDeferred<Unit>()
            val toolSeen = CompletableDeferred<ProviderEvent.ToolCallRequested>()
            val secondTurnDone = CompletableDeferred<Unit>()
            var turns = 0

            val job = launch {
                provider.connect(
                    LiveSessionOptions(
                        model = "gpt-test",
                        systemInstruction = "",
                        voiceName = "Default",
                        languageBcp47 = "en-US"
                    )
                ).takeWhile { it !is ProviderEvent.Disconnected }.collect { ev ->
                    if (ev is ProviderEvent.Connected && !connected.isCompleted) {
                        connected.complete(Unit)
                    }
                    if (ev is ProviderEvent.ToolCallRequested && !toolSeen.isCompleted) {
                        toolSeen.complete(ev)
                    }
                    if (ev is ProviderEvent.TurnCompleted) {
                        turns += 1
                        if (turns == 2 && !secondTurnDone.isCompleted) {
                            secondTurnDone.complete(Unit)
                        }
                    }
                }
            }

            connected.await()
            provider.sendUserText("Ping phone")
            val call = toolSeen.await()
            assertEquals("call_ns_1", call.callId)
            assertEquals("ping", call.name)

            provider.sendToolResult("call_ns_1", """{"ok":true}""")
            secondTurnDone.await()

            server.takeRequest()
            val req2 = server.takeRequest()
            val msgs = json.parseToJsonElement(req2.body.readUtf8()).jsonObject["messages"]!!.jsonArray
            assertEquals(listOf("system", "user", "assistant", "tool"), msgs.map { it.jsonObject["role"]!!.jsonPrimitive.content })

            val assistantMsg = msgs[2].jsonObject
            assertEquals("msg_sig_1", assistantMsg["extra_content"]!!.jsonObject["provider_opaque"]!!.jsonPrimitive.content)
            val toolCallObj = assistantMsg["tool_calls"]!!.jsonArray[0].jsonObject
            // Must never fabricate an extra_content / thought_signature when absent.
            assertFalse(toolCallObj.containsKey("extra_content"))

            provider.disconnect()
            job.join()
        }
    }

    @Test
    fun `http errors redact api key and surface recoverable provider error`() = runBlocking {
        withTimeout(10_000L) {
            val server = newServer()
            val fakeSecret = "sk-fake-secret-99999"
            server.enqueue(
                MockResponse()
                    .setResponseCode(400)
                    .setBody("""{"error":{"message":"Invalid key $fakeSecret in request"}}""")
            )

            val provider = OpenAiCompatibleTextProvider(
                config = testConfig(server.url("/v1").toString()),
                apiKey = fakeSecret,
                okHttpClient = testClient()
            )

            val connected = CompletableDeferred<Unit>()
            val errorDeferred = CompletableDeferred<ProviderEvent.Error>()
            val job = launch {
                provider.connect(
                    LiveSessionOptions(
                        model = "gemini-2.5-flash",
                        systemInstruction = "Sys",
                        voiceName = "Default",
                        languageBcp47 = "en-IN"
                    )
                ).takeWhile { it !is ProviderEvent.Disconnected }.collect { ev ->
                    if (ev is ProviderEvent.Connected && !connected.isCompleted) {
                        connected.complete(Unit)
                    }
                    if (ev is ProviderEvent.Error && !errorDeferred.isCompleted) {
                        errorDeferred.complete(ev)
                    }
                }
            }

            connected.await()
            provider.sendUserText("Hello")
            val err = errorDeferred.await()
            assertTrue(err.recoverable)
            assertFalse(err.message.contains(fakeSecret))
            assertTrue(err.message.contains("400"))

            provider.disconnect()
            job.join()
        }
    }
}
