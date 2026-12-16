package com.friday.assistant.providers

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveCodecTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `setup message omits speechConfig for Default voice and includes resumption handle when provided`() {
        val options = LiveSessionOptions(
            model = "gemini-4-live",
            systemInstruction = "Be concise.",
            voiceName = "Default",
            languageBcp47 = "en-IN",
            sessionResumptionHandle = "resume-token-123",
            tools = listOf(
                ToolDeclaration(
                    name = "toggle_torch",
                    description = "Toggle flashlight",
                    parametersSchema = buildJsonObject {
                        put("type", "object")
                    }
                )
            )
        )
        val raw = GeminiLiveCodec.buildSetupMessage(options)
        val root = json.parseToJsonElement(raw).jsonObject
        val setup = root["setup"]!!.jsonObject

        assertEquals("models/gemini-4-live", setup["model"]!!.jsonPrimitive.content)
        val genConfig = setup["generationConfig"]!!.jsonObject
        assertFalse(genConfig.containsKey("speechConfig"))
        assertEquals("resume-token-123", setup["sessionResumption"]!!.jsonObject["handle"]!!.jsonPrimitive.content)
        val fnDecls = setup["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
        assertEquals("toggle_torch", fnDecls[0].jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `parses setupComplete, resumption update, goAway, audio chunk, transcript, and toolCall`() {
        val pcmBytes = byteArrayOf(10, 0, 20, 0, 30, 0, 40, 0)
        val b64 = PcmResampler.encodeBase64(pcmBytes)

        assertEquals(
            listOf(ProviderEvent.Connected),
            GeminiLiveCodec.parseServerMessage("""{"setupComplete":{}}""")
        )

        val resumptionEvents = GeminiLiveCodec.parseServerMessage(
            """{"sessionResumptionUpdate":{"newHandle":"h_99","resumable":true}}"""
        )
        assertEquals(
            listOf(ProviderEvent.SessionResumptionUpdated("h_99", true)),
            resumptionEvents
        )

        val goAwayEvents = GeminiLiveCodec.parseServerMessage("""{"goAway":{"timeLeft":"12s"}}""")
        assertEquals(listOf(ProviderEvent.GoAwayReceived("12s")), goAwayEvents)

        val turnRaw = """
            {
              "serverContent": {
                "inputTranscription": {"text": "Hey Friday", "finished": true},
                "outputTranscription": {"text": "Hello!", "finished": false},
                "modelTurn": {
                  "parts": [
                    {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "$b64"}}
                  ]
                },
                "turnComplete": true
              },
              "toolCall": {
                "functionCalls": [
                  {"id": "call-1", "name": "set_timer", "args": {"seconds": 30}}
                ]
              }
            }
        """.trimIndent()
        val parsed = GeminiLiveCodec.parseServerMessage(turnRaw)
        assertTrue(parsed.any { it == ProviderEvent.TranscriptDelta("Hey Friday", isUser = true, isFinal = true) })
        assertTrue(parsed.any { it == ProviderEvent.TranscriptDelta("Hello!", isUser = false, isFinal = false) })
        assertTrue(parsed.any { it is ProviderEvent.AudioChunk && it.sampleRateHz == 24_000 && it.pcm16Samples.contentEquals(pcmBytes) })
        assertTrue(parsed.any { it == ProviderEvent.TurnCompleted(isAssistantTurn = true) })
        val toolEvt = parsed.filterIsInstance<ProviderEvent.ToolCallRequested>().single()
        assertEquals("call-1", toolEvt.callId)
        assertEquals("set_timer", toolEvt.name)
        assertEquals(JsonPrimitive(30), toolEvt.arguments["seconds"])
    }
}
