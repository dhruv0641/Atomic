package com.friday.assistant.ui.vision

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import androidx.core.app.NotificationCompat

/** Bounded, single-frame capture. Android supplies consent and blanks secure windows. */
class ScreenCaptureService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var requestId: String? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var finishing = false
    private var visible = true
    private val timeout = Runnable { finishCapture(null) }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { finishCapture(null) }
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) { visible = isVisible }
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (!finishing && width > 0 && height > 0) {
                runCatching { resize(width, height) }.onFailure { finishCapture(null) }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { finishCapture(null); return START_NOT_STICKY }
        val id = intent?.getStringExtra("request_id")
        val consent = intent?.getParcelableExtra("consent", Intent::class.java)
        if (requestId != null || id == null || consent == null || !ScreenCaptureRequest.isPending(id)) {
            if (requestId == null) stopSelf()
            return START_NOT_STICKY
        }
        requestId = id
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Screen reading", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 0, Intent(this, ScreenCaptureService::class.java)
                .setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("Reading one screen locally")
                .setContentText("Capture ends after one frame or within 10 seconds.")
                .setOngoing(true).setOnlyAlertOnce(true).addAction(0, "Stop", stop).build()
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val manager = getSystemService(MediaProjectionManager::class.java)
            projection = manager.getMediaProjection(Activity.RESULT_OK, consent)
            projection!!.registerCallback(callback, handler)
            val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val (width, height) = boundedSize(bounds.width(), bounds.height())
            reader = createReader(width, height)
            display = projection!!.createVirtualDisplay("FridayOneFrame", width, height,
                resources.configuration.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader!!.surface, null, handler)
            handler.postDelayed(timeout, 10_000)
        } catch (_: Exception) {
            finishCapture(null)
        }
        return START_NOT_STICKY
    }

    private fun resize(sourceWidth: Int, sourceHeight: Int) {
        val (width, height) = boundedSize(sourceWidth, sourceHeight)
        if (reader?.width == width && reader?.height == height) return
        val old = reader
        val replacement = createReader(width, height)
        try {
            display?.resize(width, height, resources.configuration.densityDpi)
            display?.surface = replacement.surface
            reader = replacement
            old?.close()
        } catch (failure: Exception) {
            replacement.close()
            throw failure
        }
    }

    private fun createReader(width: Int, height: Int): ImageReader =
        ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).also { source ->
            source.setOnImageAvailableListener({ current ->
                if (finishing || current !== reader) return@setOnImageAvailableListener
                val image = runCatching { current.acquireLatestImage() }.getOrNull()
                    ?: return@setOnImageAvailableListener
                if (!visible) { image.close(); return@setOnImageAvailableListener }
                var bitmap: Bitmap? = null
                try {
                    val plane = image.planes[0]
                    val pixels = RgbaFrameDecoder.pixels(plane.buffer, image.width, image.height,
                        plane.rowStride, plane.pixelStride)
                    bitmap = Bitmap.createBitmap(pixels, image.width, image.height, Bitmap.Config.ARGB_8888)
                } catch (_: Exception) { bitmap?.recycle(); bitmap = null }
                finally { image.close() }
                finishCapture(bitmap)
            }, handler)
        }

    private fun finishCapture(bitmap: Bitmap?) {
        if (finishing) { bitmap?.recycle(); return }
        finishing = true
        handler.removeCallbacks(timeout)
        display?.release(); display = null
        reader?.setOnImageAvailableListener(null, null)
        reader?.close(); reader = null
        val activeProjection = projection
        projection = null
        activeProjection?.unregisterCallback(callback)
        activeProjection?.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        requestId?.let { id ->
            if (bitmap != null) ScreenCaptureRequest.complete(id, bitmap) else ScreenCaptureRequest.fail(id)
        } ?: bitmap?.recycle()
        requestId = null
    }

    override fun onDestroy() { finishCapture(null); super.onDestroy() }

    companion object {
        private const val CHANNEL = "friday_screen_reading"
        private const val NOTIFICATION_ID = 8106
        private const val ACTION_STOP = "com.friday.assistant.STOP_SCREEN_READING"

        internal fun boundedSize(width: Int, height: Int): Pair<Int, Int> {
            require(width > 0 && height > 0)
            val scale = minOf(1.0, 2048.0 / maxOf(width, height))
            return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
        }
    }
}
