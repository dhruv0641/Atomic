package com.friday.assistant.core.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretRedactorTest {

    @Test
    fun `redacts Gemini Live WebSocket URL with key in query`() {
        val raw = "Connecting to wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=AIzaSyTestSecretKey123456"
        val redacted = SecretRedactor.redact(raw)

        assertFalse(redacted.contains("AIzaSyTestSecretKey123456"))
        assertFalse(redacted.contains("BidiGenerateContent"))
        assertTrue(redacted.contains("wss://generativelanguage.googleapis.com/[REDACTED_WS_PATH]"))
    }

    @Test
    fun `redacts OpenAI Bearer header and sk key`() {
        val raw = "Authorization: Bearer sk-proj-abc1234567890xyz failed with status 401"
        val redacted = SecretRedactor.redact(raw)

        assertFalse(redacted.contains("sk-proj-abc1234567890xyz"))
        assertTrue(redacted.contains("Bearer [REDACTED]"))
    }

    @Test
    fun `redacts explicit known secrets`() {
        val customKey = "my-custom-provider-secret-9988"
        val raw = "Error talking to custom server with token $customKey"
        val redacted = SecretRedactor.redact(raw, knownSecrets = listOf(customKey))

        assertFalse(redacted.contains(customKey))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun `maskForDisplay shows only last four chars`() {
        assertEquals("••••6789", SecretRedactor.maskForDisplay("AIza123456789"))
        assertEquals("Not set", SecretRedactor.maskForDisplay(""))
        assertEquals("••••", SecretRedactor.maskForDisplay("abc"))
    }
}
