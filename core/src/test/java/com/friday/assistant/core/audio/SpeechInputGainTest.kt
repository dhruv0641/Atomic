package com.friday.assistant.core.audio

import org.junit.Assert.*
import org.junit.Test

class SpeechInputGainTest {
    @Test fun quietSpeechIsBoostedButGainIsBounded() {
        val leveler = SpeechInputGain()
        repeat(40) {
            val samples = floatArrayOf(0.01f, -0.01f)
            leveler.apply(samples)
            assertTrue(samples[0] in 0.01f..0.060001f)
            assertTrue(samples[1] in -0.060001f..-0.01f)
        }
        assertTrue(leveler.gainForRms(0.01) > 5.9f)
    }
    @Test fun verySoftSpeechBelowTheOldGateIsAlsoBoosted() {
        val leveler = SpeechInputGain()
        repeat(40) { leveler.gainForRms(0.0007) }
        assertTrue(leveler.gainForRms(0.0007) > 5.9f)
    }
    @Test fun silenceAndNormalSpeechAreUnchanged() {
        val leveler = SpeechInputGain()
        val noise = floatArrayOf(0.0001f, -0.0001f)
        leveler.apply(noise)
        assertArrayEquals(floatArrayOf(0.0001f, -0.0001f), noise, 0f)
        val normal = floatArrayOf(0.2f, -0.2f)
        leveler.apply(normal)
        assertArrayEquals(floatArrayOf(0.2f, -0.2f), normal, 0f)
    }
    @Test fun suddenLoudSoundAfterQuietSpeechCannotOverflow() {
        val leveler = SpeechInputGain()
        repeat(40) { leveler.gainForRms(0.01) }
        val loud = floatArrayOf(0.95f, -0.95f)
        leveler.apply(loud)
        assertTrue(loud.all { it in -1f..1f })
        leveler.apply(floatArrayOf())
    }
}
