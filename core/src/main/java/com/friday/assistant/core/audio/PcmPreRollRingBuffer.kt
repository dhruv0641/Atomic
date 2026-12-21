package com.friday.assistant.core.audio

/**
 * Thread-safe bounded circular buffer storing recent 16 kHz mono PCM16 samples
 * so wake-to-speech handovers retain the trailing speech window (300-750 ms) without clipping.
 */
class PcmPreRollRingBuffer(
    val capacitySamples: Int = DEFAULT_PREROLL_SAMPLES
) {
    init {
        require(capacitySamples > 0) { "capacitySamples must be positive" }
    }

    private val lock = Any()
    private val buffer = ShortArray(capacitySamples)
    private var writePos = 0
    private var size = 0

    fun write(samples: ShortArray, count: Int = samples.size) {
        if (count <= 0) return
        val clamped = count.coerceAtMost(samples.size)
        synchronized(lock) {
            if (clamped >= capacitySamples) {
                val start = clamped - capacitySamples
                samples.copyInto(buffer, destinationOffset = 0, startIndex = start, endIndex = clamped)
                writePos = 0
                size = capacitySamples
                return
            }
            val firstPart = (capacitySamples - writePos).coerceAtMost(clamped)
            samples.copyInto(buffer, destinationOffset = writePos, startIndex = 0, endIndex = firstPart)
            val remaining = clamped - firstPart
            if (remaining > 0) {
                samples.copyInto(buffer, destinationOffset = 0, startIndex = firstPart, endIndex = clamped)
            }
            writePos = (writePos + clamped) % capacitySamples
            size = (size + clamped).coerceAtMost(capacitySamples)
        }
    }

    fun snapshot(): ShortArray = synchronized(lock) {
        if (size == 0) return ShortArray(0)
        val out = ShortArray(size)
        if (size < capacitySamples) {
            buffer.copyInto(out, destinationOffset = 0, startIndex = 0, endIndex = size)
        } else {
            val tailLen = capacitySamples - writePos
            buffer.copyInto(out, destinationOffset = 0, startIndex = writePos, endIndex = capacitySamples)
            if (writePos > 0) {
                buffer.copyInto(out, destinationOffset = tailLen, startIndex = 0, endIndex = writePos)
            }
        }
        out
    }

    fun snapshotAndClear(): ShortArray = synchronized(lock) {
        val snap = snapshot()
        clear()
        snap
    }

    fun currentSamples(): Int = synchronized(lock) { size }

    fun clear() {
        synchronized(lock) {
            writePos = 0
            size = 0
        }
    }

    companion object {
        // 500 ms at 16 kHz mono
        const val DEFAULT_PREROLL_SAMPLES = 8_000
    }
}
