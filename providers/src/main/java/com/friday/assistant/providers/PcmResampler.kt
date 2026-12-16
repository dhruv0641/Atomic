package com.friday.assistant.providers

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.roundToInt

/**
 * Pure Kotlin/JVM PCM16 little-endian mono audio conversion & linear resampling utilities.
 * Uses [java.util.Base64] so it runs cleanly both on Android (API 35+) and in local JVM unit tests.
 */
object PcmResampler {

    fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun decodeBase64(encoded: String): ByteArray = Base64.getDecoder().decode(encoded)

    fun resamplePcm16Bytes(
        pcm16Bytes: ByteArray,
        fromRateHz: Int,
        toRateHz: Int
    ): ByteArray {
        if (fromRateHz == toRateHz || pcm16Bytes.size < 2) return pcm16Bytes
        val inputSamples = bytesToShorts(pcm16Bytes)
        val resampled = resampleShorts(inputSamples, fromRateHz, toRateHz)
        return shortsToBytes(resampled)
    }

    fun resampleShorts(
        input: ShortArray,
        fromRateHz: Int,
        toRateHz: Int
    ): ShortArray {
        if (input.isEmpty() || fromRateHz == toRateHz || fromRateHz <= 0 || toRateHz <= 0) {
            return input
        }
        val outputLength = ((input.size.toDouble() * toRateHz.toDouble()) / fromRateHz.toDouble())
            .roundToInt()
            .coerceAtLeast(1)
        val output = ShortArray(outputLength)
        val ratio = fromRateHz.toDouble() / toRateHz.toDouble()
        for (i in 0 until outputLength) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, input.lastIndex)
            val idx1 = (idx0 + 1).coerceIn(0, input.lastIndex)
            val frac = srcPos - idx0
            val interpolated = input[idx0] * (1.0 - frac) + input[idx1] * frac
            output[i] = interpolated.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return output
    }

    fun bytesToShorts(bytes: ByteArray): ShortArray {
        val count = bytes.size / 2
        val shorts = ShortArray(count)
        ByteBuffer.wrap(bytes, 0, count * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
            .get(shorts)
        return shorts
    }

    fun shortsToBytes(shorts: ShortArray, count: Int = shorts.size): ByteArray {
        val bytes = ByteArray(count * 2)
        ByteBuffer.wrap(bytes)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
            .put(shorts, 0, count)
        return bytes
    }
}
