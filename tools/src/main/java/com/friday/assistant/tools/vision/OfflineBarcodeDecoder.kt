package com.friday.assistant.tools.vision

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer

data class DecodedBarcode(val format: String, val text: String)

/** Pure in-memory decoder. It never opens URLs, starts intents, or stores results. */
class OfflineBarcodeDecoder {
    fun decode(width: Int, height: Int, pixels: IntArray): DecodedBarcode? {
        require(width in 1..MAX_EDGE && height in 1..MAX_EDGE)
        require(width.toLong() * height == pixels.size.toLong())
        var w = width
        var h = height
        var argb = pixels
        repeat(4) {
            val source = RGBLuminanceSource(w, h, argb)
            for (candidate in listOf(source, source.invert())) {
                val reader = MultiFormatReader()
                try {
                    val result = reader.decode(BinaryBitmap(HybridBinarizer(candidate)),
                        mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to "UTF-8"))
                    require(result.text.length <= MAX_TEXT) { "Barcode payload exceeds limit" }
                    return DecodedBarcode(result.barcodeFormat.name, result.text)
                } catch (_: NotFoundException) {
                    // Try inverted pixels and quarter turns before reporting no readable code.
                } finally {
                    reader.reset()
                }
            }
            val rotated = IntArray(argb.size)
            for (y in 0 until h) for (x in 0 until w) {
                rotated[x * h + (h - 1 - y)] = argb[y * w + x]
            }
            argb = rotated
            val oldWidth = w
            w = h
            h = oldWidth
        }
        return null
    }

    companion object {
        const val MAX_EDGE = 2048
        const val MAX_TEXT = 4096
    }
}
