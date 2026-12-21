package com.friday.assistant.tools.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import android.net.Uri

/** Only explicit local provider reads; never resolves remote/cloud image sources. */
class LocalImageInput(private val context: Context) {
    fun localUri(raw: String?): Uri? {
        val uri = raw?.let(Uri::parse) ?: return null
        if (uri.scheme != "content" || uri.userInfo != null) return null
        // Picker URIs can proxy cloud media through the media authority.
        if (uri.authority == "media" && uri.pathSegments.firstOrNull()?.startsWith("picker") == true) return null
        return uri.takeIf { it.authority in setOf("media", "com.android.providers.media.documents",
            "com.android.externalstorage.documents", "com.android.providers.downloads.documents",
            context.packageName + ".fileprovider") }
    }

    fun read(uri: Uri, maxEdge: Int = 2048): Bitmap {
        require(maxEdge in 1..2048)
        require(localUri(uri.toString()) != null)
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readNBytes(MAX_BYTES + 1) }
            ?: error("Image unavailable")
        require(bytes.size <= MAX_BYTES) { "Image exceeds size limit" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..100_000 && bounds.outHeight in 1..100_000 &&
            bounds.outWidth.toLong() * bounds.outHeight <= 100_000_000L) { "Unsupported or oversized image dimensions" }
        var sample = 1
        while ((bounds.outWidth.toLong() + sample - 1) / sample > maxEdge ||
            (bounds.outHeight.toLong() + sample - 1) / sample > maxEdge) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
            ?: error("Image decode failed")
        try {
            val orientation = runCatching { ByteArrayInputStream(bytes).use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            }
            val oriented = if (matrix.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0,
                decoded.width, decoded.height, matrix, false)
            if (oriented !== decoded) decoded.recycle()
            return oriented
        } catch (failure: Throwable) { decoded.recycle(); throw failure }
        finally { bytes.fill(0) }
    }

    companion object { private const val MAX_BYTES = 16 * 1024 * 1024 }
}
