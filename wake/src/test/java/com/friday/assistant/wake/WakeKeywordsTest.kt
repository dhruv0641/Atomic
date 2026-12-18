package com.friday.assistant.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeKeywordsTest {
    @Test
    fun atomicAndHeyAtomicAreRecognizedAndCommandsPreserved() {
        assertEquals("", WakeKeywords.commandAfterWake("Atomic", "Atomic."))
        assertEquals("", WakeKeywords.commandAfterWake("Atomic", "Hey Atomic"))
        assertEquals("turn on the flashlight", WakeKeywords.commandAfterWake("Atomic", "Hey Atomic, turn on the flashlight"))
        assertNull(WakeKeywords.commandAfterWake("Atomic", "atomicity is a word"))
        assertNull(WakeKeywords.commandAfterWake("Atomic", "what is atomic physics"))
        assertNull(WakeKeywords.commandAfterWake("Atomic", "Hey Friday"))
    }

    @Test
    fun atomicUsesSherpaPhonemesWithoutContinuousSpeechRecognizerLoop() {
        assertTrue(WakeKeywords.supports(" ATOMIC "))
        assertTrue(WakeKeywords.supports("Hey Friday"))
        assertFalse(WakeKeywords.supports("anything else"))

        assertFalse(WakeKeywords.usesSpeechRecognition("Atomic"))
        assertFalse(WakeKeywords.usesSpeechRecognition("Hey Atomic"))
        assertFalse(WakeKeywords.usesSpeechRecognition("Hey Friday"))

        val atomicPhonemes = WakeKeywords.phonemes("Atomic")
        assertTrue(atomicPhonemes.contains("@Atomic"))
        assertTrue(atomicPhonemes.contains("AH0 T AA1 M IH0 K"))
        assertTrue(atomicPhonemes.contains("AY1 D AO1 M AH0 K @Atomic"))
        assertTrue(atomicPhonemes.contains("HH IY1 AE1 D AA1 M AH0 K @Atomic"))
        assertTrue(WakeKeywords.accepts("Atomic", "Atomic"))
        assertTrue(WakeKeywords.accepts("Hey Atomic", "Atomic"))
        assertFalse(WakeKeywords.accepts("Hey Friday", "Atomic"))
        assertTrue(WakeKeywords.accepts("Hey Friday", "Hey_Friday"))
    }
}
