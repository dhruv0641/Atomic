package com.friday.assistant.wake

import org.junit.Assert.*
import org.junit.Test

class WakeKeywordsTest {
    @Test fun atomicAndHeyAtomicAreRecognizedAndCommandsPreserved() {
        assertEquals("", WakeKeywords.commandAfterWake("Atomic", "Atomic."))
        assertEquals("", WakeKeywords.commandAfterWake("Atomic", "Hey Atomic"))
        assertEquals("turn on the flashlight", WakeKeywords.commandAfterWake("Atomic", "Hey Atomic, turn on the flashlight"))
        assertNull(WakeKeywords.commandAfterWake("Atomic", "atomicity is a word"))
        assertNull(WakeKeywords.commandAfterWake("Atomic", "what is atomic physics"))
        assertNull(WakeKeywords.commandAfterWake("Atomic", "Hey Friday"))
    }
    @Test fun unsupportedWakeNamesAreExplicitlyRejected() {
        assertTrue(WakeKeywords.supports(" ATOMIC "))
        assertTrue(WakeKeywords.supports("Hey Friday"))
        assertFalse(WakeKeywords.supports("anything else"))
        assertTrue(WakeKeywords.usesSpeechRecognition("Hey Atomic"))
        assertFalse(WakeKeywords.usesSpeechRecognition("Hey Friday"))
    }
}
