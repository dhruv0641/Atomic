package com.friday.assistant.ui.vision

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.friday.assistant.core.safety.VisualBounds
import kotlin.math.ceil
import kotlin.math.floor

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VisualReviewPanel(state: VisionUiState, model: VisionViewModel) {
    val bitmap = state.reviewPreview ?: return
    DisposableEffect(bitmap) { onDispose { bitmap.recycle() } }
    var start by remember(state.reviewDigest) { mutableStateOf<Offset?>(null) }
    var end by remember(state.reviewDigest) { mutableStateOf<Offset?>(null) }
    Text("Masked image preview", style = MaterialTheme.typography.titleMedium)
    Text(if (state.reviewFullMask) "OCR was uncertain, so the whole image is masked."
        else "Automatic masks: ${state.reviewMaskCount}. Drag over anything else to hide it.")
    Text("Check names, addresses, faces and other private details. Automatic detection can miss them.",
        style = MaterialTheme.typography.bodySmall)
    Box(Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height)
        .pointerInput(state.reviewDigest, state.busy, state.reviewApproved) {
            if (!state.busy && !state.reviewApproved) detectDragGestures(
                onDragStart = { start = it; end = it },
                onDragCancel = { start = null; end = null },
                onDragEnd = {
                    val a = start
                    val b = end
                    if (a != null && b != null && size.width > 0 && size.height > 0) {
                        val left = floor(minOf(a.x, b.x) * bitmap.width / size.width).toInt().coerceIn(0, bitmap.width)
                        val top = floor(minOf(a.y, b.y) * bitmap.height / size.height).toInt().coerceIn(0, bitmap.height)
                        val right = ceil(maxOf(a.x, b.x) * bitmap.width / size.width).toInt().coerceIn(0, bitmap.width)
                        val bottom = ceil(maxOf(a.y, b.y) * bitmap.height / size.height).toInt().coerceIn(0, bitmap.height)
                        if (right > left && bottom > top) model.addReviewMask(VisualBounds(left, top, right, bottom))
                    }
                    start = null; end = null
                },
                onDrag = { change, _ -> change.consume(); end = change.position })
        }) {
        Image(bitmap.asImageBitmap(), contentDescription = "Masked image for review",
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.fillMaxSize()) {
            val a = start
            val b = end
            if (a != null && b != null) drawRect(Color.Red,
                topLeft = Offset(minOf(a.x, b.x), minOf(a.y, b.y)),
                size = androidx.compose.ui.geometry.Size(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y)),
                style = Stroke(3.dp.toPx()))
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !state.busy && !state.reviewApproved, onClick = {
            model.addReviewMask(VisualBounds(0, 0, bitmap.width, bitmap.height))
        }) { Text("Mask whole image") }
        Button(enabled = !state.busy && state.externalAllowed && !state.reviewApproved,
            onClick = model::approveReview) { Text(if (state.reviewApproved) "Reviewed" else "Approve masked image") }
    }
    if (!state.externalAllowed) Text("Review locally. Privacy settings have disabled external image approval.")
    if (state.reviewApproved) {
        OutlinedTextField(state.query, model::setQuery, label = { Text("Question about this masked image") },
            enabled = !state.busy, modifier = Modifier.fillMaxWidth())
        Button(enabled = !state.busy && state.externalAllowed && state.query.isNotBlank(),
            onClick = model::prepareExternalQuestion) { Text("Ask configured Vision model") }
    }
}
