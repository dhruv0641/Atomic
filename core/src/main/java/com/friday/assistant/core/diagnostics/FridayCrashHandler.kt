package com.friday.assistant.core.diagnostics

import com.friday.assistant.core.logging.SafeLog
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Uncaught exception handler that records a redacted [CrashReport] in [CrashReportStore],
 * logs a sanitized summary via [SafeLog], and delegates cleanly to the prior handler.
 */
@Singleton
class FridayCrashHandler @Inject constructor(
    private val crashReportStore: CrashReportStore
) : Thread.UncaughtExceptionHandler {

    private val installed = AtomicBoolean(false)

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var appVersion: String = "unknown"

    fun install(
        appVersion: String,
        delegateOverride: Thread.UncaughtExceptionHandler? = null
    ) {
        this.appVersion = appVersion
        if (installed.compareAndSet(false, true)) {
            val current = delegateOverride ?: Thread.getDefaultUncaughtExceptionHandler()
            if (current !== this) {
                previousHandler = current
            }
            Thread.setDefaultUncaughtExceptionHandler(this)
        } else if (delegateOverride != null && delegateOverride !== this) {
            previousHandler = delegateOverride
        }
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            crashReportStore.recordCrash(
                threadName = thread.name,
                throwable = throwable,
                appVersion = appVersion
            )
            SafeLog.e(
                TAG,
                "Recorded uncaught ${throwable.javaClass.simpleName} on thread=${thread.name}",
                throwable
            )
        } catch (_: Throwable) {
            // Never swallow or break crash propagation if diagnostics storage fails.
        } finally {
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        private const val TAG = "CrashHandler"
    }
}
