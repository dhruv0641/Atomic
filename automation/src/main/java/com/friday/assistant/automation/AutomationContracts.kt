package com.friday.assistant.automation

data class AutomationLimits(
    val maxSteps: Int = 15,
    val maxFailures: Int = 2
)

data class UiNodeSummary(
    val viewId: String?,
    val text: String?,
    val contentDescription: String?,
    val className: String?,
    val clickable: Boolean,
    val editable: Boolean
)
