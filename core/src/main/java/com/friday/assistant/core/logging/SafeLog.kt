package com.friday.assistant.core.logging

import android.util.Log

/**
 * Wrapper around [android.util.Log] that unconditionally scrubs API keys, auth headers,
 * and full WebSocket URLs via [SecretRedactor].
 */
object SafeLog {
    private const val PREFIX = "Friday/"

    fun d(tag: String, message: String, knownSecrets: Collection<String> = emptyList()) {
        safeAndroidLog { Log.d("$PREFIX$tag", SecretRedactor.redact(message, knownSecrets)) }
    }

    fun i(tag: String, message: String, knownSecrets: Collection<String> = emptyList()) {
        safeAndroidLog { Log.i("$PREFIX$tag", SecretRedactor.redact(message, knownSecrets)) }
    }

    fun w(tag: String, message: String, throwable: Throwable? = null, knownSecrets: Collection<String> = emptyList()) {
        val redactedMsg = SecretRedactor.redact(message, knownSecrets)
        val redactedCause = throwable?.message?.let { SecretRedactor.redact(it, knownSecrets) }
        safeAndroidLog {
            if (redactedCause != null) {
                Log.w("$PREFIX$tag", "$redactedMsg (cause: $redactedCause)")
            } else {
                Log.w("$PREFIX$tag", redactedMsg)
            }
        }
    }

    fun e(tag: String, message: String, throwable: Throwable? = null, knownSecrets: Collection<String> = emptyList()) {
        val redactedMsg = SecretRedactor.redact(message, knownSecrets)
        val redactedCause = throwable?.message?.let { SecretRedactor.redact(it, knownSecrets) }
        safeAndroidLog {
            if (redactedCause != null) {
                Log.e("$PREFIX$tag", "$redactedMsg (cause: $redactedCause)")
            } else {
                Log.e("$PREFIX$tag", redactedMsg)
            }
        }
    }

    private inline fun safeAndroidLog(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) {
            // Local JVM unit tests use android.jar stubs where android.util.Log is not mocked.
        }
    }
}
