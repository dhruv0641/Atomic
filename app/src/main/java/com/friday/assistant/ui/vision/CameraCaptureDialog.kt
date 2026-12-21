package com.friday.assistant.ui.vision

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun CameraCaptureDialog(onDismiss: () -> Unit, onCaptured: (Bitmap) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val controller = remember { LifecycleCameraController(context) }
    val active = remember { AtomicBoolean(true) }
    var ready by remember { mutableStateOf(false) }
    var taking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val latestCaptured by rememberUpdatedState(onCaptured)
    val latestDismiss by rememberUpdatedState(onDismiss)
    val main = remember { ContextCompat.getMainExecutor(context) }

    DisposableEffect(controller, owner) {
        active.set(true)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            error = "Camera access is not granted."
        } else {
            controller.setEnabledUseCases(CameraController.IMAGE_CAPTURE)
            controller.imageCaptureMode = ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            controller.imageCaptureResolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
            controller.initializationFuture.addListener({
                if (active.get()) {
                    runCatching {
                        controller.initializationFuture.get()
                        check(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                        controller.cameraSelector = if (controller.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
                            CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                        controller.bindToLifecycle(owner)
                        ready = true
                    }.onFailure { error = "Camera unavailable. Check permission and try again." }
                }
            }, main)
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { active.set(false); controller.unbind(); latestDismiss() }
            if (event == Lifecycle.Event.ON_START &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                active.set(false); controller.unbind(); latestDismiss()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { active.set(false); owner.lifecycle.removeObserver(observer); controller.unbind() }
    }

    val previewController = controller
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Capture for local reading", style = MaterialTheme.typography.titleLarge)
                Text("Nothing is captured until you tap Capture. The image is kept in memory and cleared after reading.")
                AndroidView(factory = { PreviewView(it).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    this.controller = previewController
                } }, modifier = Modifier.fillMaxWidth().weight(1f))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onDismiss) { Text("Cancel") }
                    Button(enabled = ready && !taking, onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                            error = "Camera access was revoked."
                        } else {
                            taking = true
                            runCatching {
                                controller.takePicture(Dispatchers.Default.asExecutor(), object : ImageCapture.OnImageCapturedCallback() {
                                    override fun onCaptureSuccess(image: ImageProxy) {
                                        var result: Bitmap? = null
                                        var working: Bitmap? = null
                                        try {
                                            val original = image.toBitmap()
                                            working = original
                                            val rotation = image.imageInfo.rotationDegrees
                                            val oriented = if (rotation == 0) original else Bitmap.createBitmap(original, 0, 0,
                                                original.width, original.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
                                            if (oriented !== original) original.recycle()
                                            working = oriented
                                            val scale = minOf(1f, 2048f / maxOf(oriented.width, oriented.height))
                                            result = if (scale < 1f) Bitmap.createScaledBitmap(oriented,
                                                (oriented.width * scale).toInt().coerceAtLeast(1),
                                                (oriented.height * scale).toInt().coerceAtLeast(1), true) else oriented
                                            if (result !== oriented) oriented.recycle()
                                            working = null
                                        } catch (_: Exception) {
                                            // No image or exception contents are logged.
                                        } finally { working?.recycle(); image.close() }
                                        val captured = result
                                        main.execute {
                                            taking = false
                                            if (!active.get()) captured?.recycle()
                                            else if (captured == null) error = "Capture failed. Try again."
                                            else { latestCaptured(captured); latestDismiss() }
                                        }
                                    }
                                    override fun onError(exception: ImageCaptureException) {
                                        main.execute { if (active.get()) { taking = false; error = "Capture failed. Try again." } }
                                    }
                                })
                            }.onFailure { taking = false; error = "Camera is not ready. Try again." }
                        }
                    }) { Text(if (taking) "Capturing…" else "Capture") }
                }
            }
        }
    }
}
