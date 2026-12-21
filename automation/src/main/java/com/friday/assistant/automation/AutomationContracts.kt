package com.friday.assistant.automation

data class AutomationLimits(
    val maxSteps: Int = 15,
    val maxFailures: Int = 2,
    val maxUnchangedObservations: Int = 2
)

data class UiBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
}

data class UiNodeSummary(
    val viewId: String?,
    val text: String?,
    val contentDescription: String?,
    val className: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val role: String? = null,
    val bounds: UiBounds? = null,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val scrollable: Boolean = false,
    val focused: Boolean = false,
    val password: Boolean = false,
    val depth: Int = 0
)

data class SemanticSelector(
    val query: String? = null,
    val viewId: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val role: String? = null,
    val editableOnly: Boolean = false,
    val clickableOnly: Boolean = false,
    val localizedAliases: List<String> = emptyList()
)

data class SemanticScreenSnapshot(
    val packageName: String,
    val windowId: Int?,
    val windowTitle: String?,
    val fingerprint: String,
    val nodes: List<UiNodeSummary>,
    val sensitiveDetection: SensitiveScreenDetection,
    val capturedAtMs: Long = System.currentTimeMillis()
)

data class ScreenTransitionEvent(
    val packageName: String?,
    val windowId: Int?,
    val eventType: Int,
    val timestampMs: Long = System.currentTimeMillis()
)

data class SensitiveScreenDetection(
    val isSensitive: Boolean,
    val reason: String? = null
)
