package com.friday.assistant.providers

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiRealtimeCodecTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `session update uses GA schema with audio-only output modality and marin fallback voice`() {
        val raw = OpenAiRealtimeCodec.buildSessionUpdateMessage(
            LiveSessionOptions(
                model = "gpt-realtime-2.1",
                systemInstruction = "Help quickly.",
                voiceName = "Default",
                languageBcp47 = "en-IN",
                recentTranscriptSummary = "User: Hi"
            )
        )
        val root = json.parseToJsonElement(raw).jsonObject
        assertEquals("session.update", root["type"]!!.jsonPrimitive.content)
        val session = root["session"]!!.jsonObject
        assertEquals("realtime", session["type"]!!.jsonPrimitive.content)
        assertEquals("gpt-realtime-2.1", session["model"]!!.jsonPrimitive.content)
        val modalities = session["output_modalities"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("audio"), modalities)
        val audio = session["audio"]!!.jsonObject
        assertEquals("semantic_vad", audio["input"]!!.jsonObject["turn_detection"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("marin", audio["output"]!!.jsonObject["voice"]!!.jsonPrimitive.content)
    }

    @Test
    fun `parses session lifecycle, audio delta, transcript, barge-in, and function calls`() {
        assertEquals(
            OpenAiRealtimeFrame.SessionCreated,
            OpenAiRealtimeCodec.parseServerMessage("""{"type":"session.created"}""")
        )
        assertEquals(
            OpenAiRealtimeFrame.Emitted(listOf(ProviderEvent.Connected)),
            OpenAiRealtimeCodec.parseServerMessage("""{"type":"session.updated"}""")
        )
        assertEquals(
            OpenAiRealtimeFrame.Emitted(listOf(ProviderEvent.Interrupted)),
            OpenAiRealtimeCodec.parseServerMessage("""{"type":"input_audio_buffer.speech_started"}""")
        )

        val pcmBytes = byteArrayOf(1, 2, 3, 4)
        val b64 = PcmResampler.encodeBase64(pcmBytes)
        val audioFrame = OpenAiRealtimeCodec.parseServerMessage(
            """{"type":"response.output_audio.delta","delta":"$b64"}"""
        ) as OpenAiRealtimeFrame.Emitted
        val chunk = audioFrame.events.single() as ProviderEvent.AudioChunk
        assertEquals(24_000, chunk.sampleRateHz)
        assertTrue(chunk.pcm16Samples.contentEquals(pcmBytes))

        val doneFrame = OpenAiRealtimeCodec.parseServerMessage(
            """
            {
              "type": "response.done",
              "response": {
                "status": "completed",
                "output": [
                  {
                    "type": "function_call",
                    "call_id": "fc_42",
                    "name": "open_app",
                    "arguments": "{\"app\":\"maps\"}"
                  }
                ]
              }
            }
            """.trimIndent()
        ) as OpenAiRealtimeFrame.Emitted
        val toolCall = doneFrame.events.filterIsInstance<ProviderEvent.ToolCallRequested>().single()
        assertEquals("fc_42", toolCall.callId)
        assertEquals("open_app", toolCall.name)
        assertEquals("maps", toolCall.arguments["app"]!!.jsonPrimitive.content)
        assertTrue(doneFrame.events.any { it == ProviderEvent.TurnCompleted(isAssistantTurn = true) })

        // Benign empty commit error must be ignored cleanly
        val emptyCommit = OpenAiRealtimeCodec.parseServerMessage(
            """{"type":"error","error":{"code":"input_audio_buffer_commit_empty","message":"empty"}}"""
        ) as OpenAiRealtimeFrame.Emitted
        assertTrue(emptyCommit.events.isEmpty())
    }
}
