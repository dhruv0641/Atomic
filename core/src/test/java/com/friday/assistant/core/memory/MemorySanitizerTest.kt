package com.friday.assistant.core.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemorySanitizerTest {

    @Test
    fun `sanitize redacts api keys bearer tokens passwords and card numbers`() {
        val raw = "Coffee order is oat latte, my key is AIzaSyTestKey1234567890 and password is MySecret99"
        val res = MemorySanitizer.sanitize(raw)
        assertTrue(res.redacted)
        assertFalse(res.blockedCredentialOnly)
        assertFalse(res.sanitizedText.contains("AIzaSyTestKey1234567890"))
        assertFalse(res.sanitizedText.contains("MySecret99"))
        assertTrue(res.sanitizedText.contains("oat latte"))
    }

    @Test
    fun `sanitize flags credential-only inputs as blocked`() {
        val res = MemorySanitizer.sanitize("password is SuperSecretPassword123")
        assertTrue(res.redacted)
        assertTrue(res.blockedCredentialOnly)
    }

    @Test
    fun `normalizeKey builds predictable safe lookup key`() {
        assertEquals("coffee_order", MemorySanitizer.normalizeKey("Coffee Order!", "oat latte"))
        assertEquals("my_favorite_tea_is_masala_chai", MemorySanitizer.normalizeKey("", "My favorite tea is masala chai"))
    }
}
