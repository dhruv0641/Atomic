package com.friday.assistant.core.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SpeechInputGainTest {
    @Test
    fun quietSpeechIsBoostedButGainIsBounded() {
        val leveler = SpeechInputGain()
        repeat(40) {
            val samples = floatArrayOf(0.01f, -0.01f)
            leveler.apply(samples)
            assertTrue(samples[0] in 0.01f..0.060001f)
            assertTrue(samples[1] in -0.060001f..-0.01f)
        }
        assertTrue(leveler.gainForRms(0.01) > 5.9f)
    }

    @Test
    fun verySoftSpeechBelowTheOldGateIsAlsoBoosted() {
        val leveler = SpeechInputGain()
        repeat(40) { leveler.gainForRms(0.0007) }
        assertTrue(leveler.gainForRms(0.0007) > 5.9f)
    }

    @Test
    fun silenceAndNormalSpeechAreUnchanged() {
        val leveler = SpeechInputGain()
        val noise = floatArrayOf(0.0001f, -0.0001f)
        leveler.apply(noise)
        assertArrayEquals(floatArrayOf(0.0001f, -0.0001f), noise, 0f)
        val normal = floatArrayOf(0.2f, -0.2f)
        leveler.apply(normal)
        assertArrayEquals(floatArrayOf(0.2f, -0.2f), normal, 0f)
    }

    @Test
    fun suddenLoudSoundAfterQuietSpeechCannotOverflowAndUsesSoftLimiter() {
        val leveler = SpeechInputGain()
        repeat(40) { leveler.gainForRms(0.01) }
        val loud = floatArrayOf(0.95f, -0.95f)
        val metrics = leveler.applyWithMetrics(loud)
        assertTrue(loud.all { it in -1f..1f })
        assertTrue(metrics.softLimitedSamples > 0)
        leveler.apply(floatArrayOf())
    }

    @Test
    fun adaptiveNoiseFloorSuppressesSteadyElevatedNoiseAndBoostsSpeechAboveIt() {
        val leveler = SpeechInputGain(
            adaptiveNoiseFloor = true,
            route = AudioInputRoute.VOICE_RECOGNITION
        )
        // Simulate steady ambient fan noise around 0.015 RMS (-36.5 dBFS) across > 2s
        repeat(80) {
            val metrics = leveler.applyWithMetrics(floatArrayOf(0.015f, -0.015f))
            if (it > 60) {
                assertTrue("Steady background noise gain should settle near 1x, got ${metrics.appliedGain}", metrics.appliedGain < 1.5f)
            }
        }
        assertTrue(leveler.currentNoiseFloorRms() > 0.005)

        // Sudden speech clearly above noise floor should receive positive gain boost
        var speechMetrics: AudioFrameMetrics? = null
        repeat(15) {
            speechMetrics = leveler.applyWithMetrics(floatArrayOf(0.035f, -0.035f))
        }
        val latest = speechMetrics!!
        assertTrue("Speech above noise floor should have SNR > 4 dB", latest.snrDb > 4.0f)
        assertTrue("Speech above noise floor should receive gain > 1.2x", latest.appliedGain > 1.2f)
    }

    @Test
    fun pcm16ConversionBoundsOutputWithoutOverflow() {
        val leveler = SpeechInputGain(adaptiveNoiseFloor = false, route = AudioInputRoute.BLUETOOTH_SCO)
        repeat(20) { leveler.gainForRms(0.01) }
        val pcm = shortArrayOf(300, -300, 30000, -30000)
        val bytes = ByteArray(8)
        val metrics = leveler.applyPcm16(pcm, pcm.size, bytes)
        assertEquals(0, bytes.size % 2)
        assertTrue(abs(metrics.peakDbfs) <= 90f)
        assertTrue(metrics.softLimitedSamples > 0)
    }
}
