package com.friday.assistant.providers

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PcmResamplerTest {

    @Test
    fun `base64 encode and decode roundtrip preserves bytes`() {
        val sample = byteArrayOf(0x01, 0x02, 0x7F, -128, -1, 42)
        val encoded = PcmResampler.encodeBase64(sample)
        val decoded = PcmResampler.decodeBase64(encoded)
        assertArrayEquals(sample, decoded)
    }

    @Test
    fun `resamples 16kHz to 24kHz and back with expected sample counts`() {
        // 20 ms @ 16 kHz = 320 samples (640 bytes)
        val inShorts = ShortArray(320) { i -> ((i * 50) % 10_000).toShort() }
        val inBytes = PcmResampler.shortsToBytes(inShorts)

        val upBytes = PcmResampler.resamplePcm16Bytes(inBytes, 16_000, 24_000)
        assertEquals(480 * 2, upBytes.size)

        val downBytes = PcmResampler.resamplePcm16Bytes(upBytes, 24_000, 16_000)
        assertEquals(320 * 2, downBytes.size)
    }
}
