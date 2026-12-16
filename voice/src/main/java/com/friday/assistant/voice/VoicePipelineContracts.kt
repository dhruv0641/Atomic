package com.friday.assistant.voice

enum class RoutingPath {
    FAST_PATH,
    CLOUD_PATH
}

enum class VoiceState {
    IDLE,
    WAKE_LISTENING,
    LISTENING,
    THINKING,
    SPEAKING,
    AWAITING_CONFIRMATION
}
