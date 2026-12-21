package com.friday.assistant.ui.vision

import java.nio.ByteBuffer

/** Reads only meaningful pixels: the final row need not include trailing padding. */
internal object RgbaFrameDecoder {
    fun pixels(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): IntArray {
        require(width in 1..2048 && height in 1..2048 && pixelStride == 4)
        require(rowStride >= width * pixelStride && rowStride <= 32_768)
        val input = buffer.duplicate()
        val origin = input.position()
        val required = (height - 1L) * rowStride + width * pixelStride
        require(required <= input.remaining())
        val output = IntArray(width * height)
        val row = ByteArray(width * pixelStride)
        repeat(height) { y ->
            input.position(origin + y * rowStride)
            input.get(row)
            repeat(width) { x ->
                val offset = x * 4
                val red = row[offset].toInt() and 255
                val green = row[offset + 1].toInt() and 255
                val blue = row[offset + 2].toInt() and 255
                val alpha = row[offset + 3].toInt() and 255
                output[y * width + x] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
        return output
    }
}
