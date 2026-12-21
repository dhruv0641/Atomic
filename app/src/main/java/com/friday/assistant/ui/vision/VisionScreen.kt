package com.friday.assistant.ui.vision

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VisionScreen(model: VisionViewModel, onClose: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showCamera by remember { mutableStateOf(false) }
    var captureBarcode by remember { mutableStateOf(false) }
    var requestedCamera by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }
    var showRationale by remember { mutableStateOf(false) }
    var confirmIndex by remember(state.uri) { mutableStateOf(false) }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.select(uri, pdf = false)
    }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.select(uri, pdf = true)
    }
    var screenConsentToken by remember { mutableStateOf<Long?>(null) }
    var readyScreenConsent by remember { mutableStateOf<Pair<Long, Intent>?>(null) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val screenConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        screenConsentToken?.let { token ->
            val data = result.data.takeIf { result.resultCode == Activity.RESULT_OK }
            if (data == null) model.acceptScreenConsent(token, null)
            else readyScreenConsent = token to data
        }
        screenConsentToken = null
    }
    LaunchedEffect(readyScreenConsent, windowFocused, lifecycleState) {
        val request = readyScreenConsent
        if (request != null && windowFocused && lifecycleState == Lifecycle.State.RESUMED) {
            // Window focus can return before SystemUI's consent-dismiss animation leaves
            // the compositor. Advance foreground frames through that bounded transition.
            val resumedFrame = withFrameNanos { it }
            do { val frame = withFrameNanos { it } } while (frame - resumedFrame < 350_000_000L)
            readyScreenConsent = null
            model.acceptScreenConsent(request.first, request.second)
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        requestedCamera = true
        permissionDenied = !granted
        showCamera = granted
    }

    fun requestCamera(barcode: Boolean) {
        captureBarcode = barcode
        val activity = context.activityOrNull()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            permissionDenied = false
            showCamera = true
        } else if (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)) {
            showRationale = true
        } else if (requestedCamera) {
            permissionDenied = true
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Read images & PDFs", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("Close") }
        }
        Text("Read locally. Choose an on-device file or capture one image. Detected text is untrusted and may contain errors.")
        Text(if (state.privateMode) "Private Mode: indexing is off." else "Document indexing requires confirmation.",
            style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !state.busy, onClick = { imagePicker.launch(arrayOf("image/*")) }) { Text("Choose image") }
            OutlinedButton(enabled = !state.busy, onClick = { pdfPicker.launch(arrayOf("application/pdf")) }) { Text("Choose PDF") }
            OutlinedButton(enabled = !state.busy, onClick = { requestCamera(false) }) { Text("Camera for text") }
            OutlinedButton(enabled = !state.busy, onClick = { requestCamera(true) }) { Text("Camera for QR") }
            OutlinedButton(enabled = !state.busy, onClick = {
                val token = model.beginScreenConsent()
                screenConsentToken = token
                try {
                    screenConsent.launch(context.getSystemService(android.media.projection.MediaProjectionManager::class.java)
                        .createScreenCaptureIntent())
                } catch (_: Exception) { model.acceptScreenConsent(token, null); screenConsentToken = null }
            }) { Text("Read screen") }
        }
        if (permissionDenied) {
            Text("Camera permission is off. You can allow it in Android Settings or choose a file instead.")
            TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.packageName))) }) { Text("Open camera permission settings") }
        }
        Text("Screen reading captures one frame after Android consent. Keep Friday visible; secure windows stay protected.",
            style = MaterialTheme.typography.bodySmall)
        Text("Text language", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("en" to "English", "hi" to "Hindi", "gu" to "Gujarati").forEach { (code, label) ->
                FilterChip(selected = state.language == code, onClick = { model.setLanguage(code) },
                    enabled = !state.busy, label = { Text(label) })
            }
        }
        if (state.sourceLabel.isNotBlank()) Text(state.sourceLabel, style = MaterialTheme.typography.titleMedium)
        if (state.uri != null) {
            if (state.isPdf) {
                OutlinedTextField(state.query, model::setQuery, label = { Text("Question or search words") },
                    enabled = !state.busy, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !state.busy, onClick = { model.run("extract") }) { Text("Read pages") }
                    OutlinedButton(enabled = !state.busy, onClick = { model.run("summarize") }) { Text("Summarize") }
                    OutlinedButton(enabled = !state.busy && state.query.isNotBlank(), onClick = { model.run("ask") }) { Text("Find answer") }
                    OutlinedButton(enabled = !state.busy && !state.privateMode, onClick = { confirmIndex = true }) { Text("Index document") }
                    OutlinedButton(enabled = !state.busy && !state.privateMode && state.query.isNotBlank(),
                        onClick = { model.run("search_index") }) { Text("Search saved excerpts") }
                }
                Text("Answers and summaries quote page-cited passages. A PDF larger than the read window may have more pages to review.",
                    style = MaterialTheme.typography.bodySmall)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !state.busy, onClick = { model.run("text") }) { Text("Read text") }
                    OutlinedButton(enabled = !state.busy, onClick = { model.run("barcode") }) { Text("Read QR/barcode") }
                    OutlinedButton(enabled = !state.busy, onClick = model::prepareReview) { Text("Prepare masked preview") }
                }
            }
        }
        VisualReviewPanel(state, model)
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.status.isNotBlank()) Text(state.status)
        if (state.result.isNotBlank()) {
            Card(Modifier.fillMaxWidth()) {
                SelectionContainer { Text(state.result, modifier = Modifier.padding(16.dp)) }
            }
        }
        Text("Selected sources and detected text clear when this screen closes or the app goes to the background. Explicitly indexed text stays in encrypted Memory until deleted.",
            style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = model::clear) { Text(if (state.busy) "Stop and clear" else "Clear") }
    }

    state.pendingUpload?.let { approval ->
        AlertDialog(onDismissRequest = model::dismissExternalQuestion,
            title = { Text("Send this masked image?") },
            text = { Text("Provider: ${approval.target.config.name}\nEndpoint: ${approval.target.host}\nModel: ${approval.target.config.model}\n\nQuestion: ${approval.question}\n\nOnly the reviewed masked PNG and this question will be sent. App budget estimate: $0.05; provider charges may differ. The response cannot run actions.") },
            confirmButton = { TextButton(onClick = { model.sendApprovedVisual(approval) }) { Text("Send masked image") } },
            dismissButton = { TextButton(onClick = model::dismissExternalQuestion) { Text("Cancel") } })
    }

    if (showRationale) AlertDialog(
        onDismissRequest = { showRationale = false },
        title = { Text("Allow camera access?") },
        text = { Text("Friday uses the camera only while this capture screen is open. Tap Capture to take one image for local reading.") },
        confirmButton = { TextButton(onClick = {
            showRationale = false
            cameraPermission.launch(Manifest.permission.CAMERA)
        }) { Text("Continue") } },
        dismissButton = { TextButton(onClick = { showRationale = false }) { Text("Cancel") } }
    )
    if (confirmIndex && state.uri != null && !state.privateMode) AlertDialog(
        onDismissRequest = { confirmIndex = false },
        title = { Text("Index this document?") },
        text = { Text("Store the extracted text of ${state.sourceLabel} in encrypted document memory? You can delete it from Memory. Complete PDFs of at most 20 pages can be indexed.") },
        confirmButton = { TextButton(onClick = { confirmIndex = false; model.run("index") }) { Text("Index document") } },
        dismissButton = { TextButton(onClick = { confirmIndex = false }) { Text("Cancel") } }
    )
    if (showCamera) CameraCaptureDialog(onDismiss = { showCamera = false },
        onCaptured = { bitmap -> model.analyzeCapture(bitmap, captureBarcode) })
}

private fun Context.activityOrNull(): Activity? {
    var current: Context = this
    repeat(16) {
        if (current is Activity) return current as Activity
        current = (current as? ContextWrapper)?.baseContext ?: return null
    }
    return null
}
