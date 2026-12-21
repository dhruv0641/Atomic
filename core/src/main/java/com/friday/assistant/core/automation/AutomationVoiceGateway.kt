package com.friday.assistant.core.automation

import javax.inject.Inject
import javax.inject.Singleton

/** In-process dispatch only; no transcript is buffered or persisted here. */
@Singleton
class AutomationVoiceGateway @Inject constructor() {
    @Volatile private var handler: ((String) -> Boolean)? = null
    fun register(handler: (String) -> Boolean) { this.handler = handler }
    fun dispatch(utterance: String): Boolean = utterance.length <= 160 && handler?.invoke(utterance) == true
}
