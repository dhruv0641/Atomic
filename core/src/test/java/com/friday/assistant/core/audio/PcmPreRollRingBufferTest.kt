package com.friday.assistant.core.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PcmPreRollRingBufferTest {

    @Test
    fun wrapsAroundAndPreservesMostRecentSamplesInOrder() {
        val ring = PcmPreRollRingBuffer(capacitySamples = 5)
        ring.write(shortArrayOf(1, 2, 3))
        assertEquals(3, ring.currentSamples())
        assertArrayEquals(shortArrayOf(1, 2, 3), ring.snapshot())

        ring.write(shortArrayOf(4, 5, 6, 7))
        assertEquals(5, ring.currentSamples())
        assertArrayEquals(shortArrayOf(3, 4, 5, 6, 7), ring.snapshotAndClear())
        assertEquals(0, ring.currentSamples())
    }

    @Test
    fun writeLargerThanCapacityRetainsTail() {
        val ring = PcmPreRollRingBuffer(capacitySamples = 4)
        ring.write(shortArrayOf(10, 20, 30, 40, 50, 60))
        assertArrayEquals(shortArrayOf(30, 40, 50, 60), ring.snapshot())
    }
}
