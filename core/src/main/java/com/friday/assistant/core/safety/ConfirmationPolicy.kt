package com.friday.assistant.core.safety

enum class ActionCategory {
    READ_INFO,
    DEVICE_CONTROL,
    CALL,
    SEND_MESSAGE,
    POST_SOCIAL,
    DELETE,
    INSTALL,
    CHANGE_ACCOUNT,
    SCREEN_STEP,
    PLUGIN_TOOL
}

enum class ConfirmationSource {
    ON_SCREEN_BUTTON,
    USER_VOICE_AFTER_READBACK,
    ASSISTANT_TTS_AUDIO,
    NOTIFICATION_TEXT,
    SCREEN_TEXT,
    NONE
}

data class ConfirmationRequest(
    val actionCategory: ActionCategory,
    val riskLevel: RiskLevel,
    val summary: String,
    val readBackCompleted: Boolean,
    val isAssistantSpeaking: Boolean
)

sealed interface ConfirmationDecision {
    data object Approved : ConfirmationDecision
    data class Rejected(val reason: String) : ConfirmationDecision
}

/**
 * Code-enforced confirmation policy (never delegated solely to an LLM prompt).
 *
 * High-risk actions (calls, messages, posts, deletes, installs, account changes)
 * require an explicit on-screen button press or live user voice after read-back.
 * Assistant TTS audio, notifications, and screen text can never count as confirmation.
 */
object ConfirmationPolicy {

    private val mandatoryHighRiskCategories = setOf(
        ActionCategory.CALL,
        ActionCategory.SEND_MESSAGE,
        ActionCategory.POST_SOCIAL,
        ActionCategory.DELETE,
        ActionCategory.INSTALL,
        ActionCategory.CHANGE_ACCOUNT
    )

    fun requiresConfirmation(
        category: ActionCategory,
        riskLevel: RiskLevel,
        confirmCalls: Boolean = true,
        confirmMessages: Boolean = true,
        confirmPosts: Boolean = true,
        confirmDeletes: Boolean = true
    ): Boolean {
        if (riskLevel == RiskLevel.HIGH) return true
        return when (category) {
            ActionCategory.CALL -> confirmCalls
            ActionCategory.SEND_MESSAGE -> confirmMessages
            ActionCategory.POST_SOCIAL -> confirmPosts
            ActionCategory.DELETE -> confirmDeletes
            ActionCategory.INSTALL, ActionCategory.CHANGE_ACCOUNT -> true
            else -> false
        }
    }

    fun evaluateConfirmation(
        request: ConfirmationRequest,
        source: ConfirmationSource,
        spokenPhrase: String? = null
    ): ConfirmationDecision {
        // Untrusted sources can NEVER approve any action.
        when (source) {
            ConfirmationSource.ASSISTANT_TTS_AUDIO ->
                return ConfirmationDecision.Rejected("Assistant audio cannot confirm actions")
            ConfirmationSource.NOTIFICATION_TEXT ->
                return ConfirmationDecision.Rejected("Notification text cannot confirm actions")
            ConfirmationSource.SCREEN_TEXT ->
                return ConfirmationDecision.Rejected("Screen text cannot confirm actions")
            ConfirmationSource.NONE ->
                return ConfirmationDecision.Rejected("No confirmation provided")
            ConfirmationSource.ON_SCREEN_BUTTON ->
                return ConfirmationDecision.Approved
            ConfirmationSource.USER_VOICE_AFTER_READBACK -> {
                if (!request.readBackCompleted) {
                    return ConfirmationDecision.Rejected("Read-back must complete before voice confirmation")
                }
                if (request.isAssistantSpeaking) {
                    return ConfirmationDecision.Rejected("Rejected voice confirmation while assistant is speaking")
                }
                if (!isAffirmativePhrase(spokenPhrase)) {
                    return ConfirmationDecision.Rejected("Spoken phrase is not an explicit affirmative")
                }
                return ConfirmationDecision.Approved
            }
        }
    }

    fun isMandatoryHighRisk(category: ActionCategory): Boolean =
        category in mandatoryHighRiskCategories

    fun isAffirmativePhrase(phrase: String?): Boolean {
        if (phrase.isNullOrBlank()) return false
        val normalized = phrase.trim().lowercase().replace(Regex("[^a-z0-9\\s]"), "")
        return normalized in affirmativePhrases
    }

    private val affirmativePhrases = setOf(
        "yes",
        "yes do it",
        "yes confirm",
        "confirm",
        "go ahead",
        "haan",
        "ha",
        "han",
        "kar do"
    )
}
