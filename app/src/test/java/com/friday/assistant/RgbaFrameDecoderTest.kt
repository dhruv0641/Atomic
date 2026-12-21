package com.friday.assistant

import com.friday.assistant.ui.vision.RgbaFrameDecoder
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class RgbaFrameDecoderTest {
    @Test fun handlesRowPaddingOffsetAndUnpaddedLastRowWithoutChangingBuffer() {
        val source = ByteBuffer.wrap(byteArrayOf(99,
            -1, 0, 0, -1, 0, -1, 0, -1, 44, 44, 44, 44,
            0, 0, -1, -1, -1, -1, -1, -1))
        source.position(1)
        assertArrayEquals(intArrayOf(0xffff0000.toInt(), 0xff00ff00.toInt(),
            0xff0000ff.toInt(), 0xffffffff.toInt()), RgbaFrameDecoder.pixels(source, 2, 2, 12, 4))
        assertEquals(1, source.position())
    }

    @Test fun rejectsShortBufferAndUnboundedDimensions() {
        listOf<() -> Unit>(
            { RgbaFrameDecoder.pixels(ByteBuffer.allocate(4), 2, 2, 8, 4) },
            { RgbaFrameDecoder.pixels(ByteBuffer.allocate(4), 2049, 1, 8196, 4) },
            { RgbaFrameDecoder.pixels(ByteBuffer.allocate(4), 1, 1, 4, 3) }
        ).forEach { action ->
            try { action(); fail("Invalid frame was accepted") } catch (_: IllegalArgumentException) { }
        }
    }
}
