package com.friday.assistant.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PcmAudioMathTest {

    @Test
    fun pcm16ToFloatNormalizesRange() {
        val pcm = shortArrayOf(0, Short.MAX_VALUE, Short.MIN_VALUE)
        val floats = PcmAudioMath.pcm16ToFloat(pcm)
        assertEquals(0.0f, floats[0], 1e-6f)
        assertTrue(floats[1] > 0.999f && floats[1] <= 1.0f)
        assertEquals(-1.0f, floats[2], 1e-6f)
    }

    @Test
    fun computeRmsDbfsReturnsSilenceFloorForZeros() {
        val silence = ShortArray(512)
        assertEquals(-90f, PcmAudioMath.computeRmsDbfs(silence), 0.01f)
    }

    @Test
    fun computeRmsDbfsHandlesFullScaleSquareWave() {
        val fullScale = ShortArray(512) { Short.MAX_VALUE }
        val db = PcmAudioMath.computeRmsDbfs(fullScale)
        assertTrue(abs(db) < 0.05f)
    }

    @Test
    fun percentileComputesP50AndP95() {
        val samples = (1L..100L).toList().shuffled()
        assertEquals(50L, PcmAudioMath.percentile(samples, 0.50))
        assertEquals(95L, PcmAudioMath.percentile(samples, 0.95))
    }
}
