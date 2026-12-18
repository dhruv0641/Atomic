package com.friday.assistant.system

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.friday.assistant.core.safety.BiometricAuthOutcome
import com.friday.assistant.core.safety.BiometricAuthorizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Android BiometricPrompt + Device Credential authorizer for sensitive/HIGH-risk actions (P3-6).
 * Tracks the currently resumed [FragmentActivity] via [Application.ActivityLifecycleCallbacks]
 * so backgrounded tool gates fail closed cleanly instead of crashing or silently bypassing.
 */
@Singleton
class AndroidBiometricAuthorizer @Inject constructor(
    @ApplicationContext private val context: Context
) : BiometricAuthorizer, Application.ActivityLifecycleCallbacks {

    @Volatile
    private var resumedActivityRef: WeakReference<FragmentActivity>? = null

    override fun isAvailable(): Boolean {
        val manager = BiometricManager.from(context)
        val status = manager.canAuthenticate(AUTHENTICATORS)
        return status == BiometricManager.BIOMETRIC_SUCCESS
    }

    override suspend fun authenticate(title: String, subtitle: String): BiometricAuthOutcome {
        val activity = resumedActivityRef?.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            return BiometricAuthOutcome.Unavailable("Foreground app screen is required for biometric verification")
        }
        if (!isAvailable()) {
            return BiometricAuthOutcome.Unavailable("Device biometric or screen lock credential not enrolled")
        }

        return withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                val executor = ContextCompat.getMainExecutor(activity)
                val prompt = BiometricPrompt(
                    activity,
                    executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (cont.isActive) cont.resume(BiometricAuthOutcome.Succeeded)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (!cont.isActive) return
                            val outcome = when (errorCode) {
                                BiometricPrompt.ERROR_USER_CANCELED,
                                BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                                BiometricPrompt.ERROR_CANCELED -> BiometricAuthOutcome.Cancelled
                                else -> BiometricAuthOutcome.Failed(errString.toString())
                            }
                            cont.resume(outcome)
                        }

                        override fun onAuthenticationFailed() {
                            // User can retry until BiometricPrompt emits terminal error/success
                        }
                    }
                )
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setAllowedAuthenticators(AUTHENTICATORS)
                    .build()

                cont.invokeOnCancellation {
                    runCatching { prompt.cancelAuthentication() }
                }
                prompt.authenticate(info)
            }
        }
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity is FragmentActivity) {
            resumedActivityRef = WeakReference(activity)
        }
    }

    override fun onActivityPaused(activity: Activity) {
        val current = resumedActivityRef?.get()
        if (current === activity) {
            resumedActivityRef = null
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    companion object {
        private const val AUTHENTICATORS =
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }
}
