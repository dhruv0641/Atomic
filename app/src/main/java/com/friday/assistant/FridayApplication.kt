package com.friday.assistant

import android.app.Application
import com.friday.assistant.core.diagnostics.FridayCrashHandler
import com.friday.assistant.core.safety.AuthorizationEngine
import com.friday.assistant.plugins.PluginHostManager
import com.friday.assistant.system.AndroidBiometricAuthorizer
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class FridayApplication : Application() {

    @Inject
    lateinit var pluginHostManager: PluginHostManager

    @Inject
    lateinit var crashHandler: FridayCrashHandler

    @Inject
    lateinit var authorizationEngine: AuthorizationEngine

    @Inject
    lateinit var androidBiometricAuthorizer: AndroidBiometricAuthorizer

    override fun onCreate() {
        super.onCreate()
        crashHandler.install(appVersion = BuildConfig.VERSION_NAME)
        registerActivityLifecycleCallbacks(androidBiometricAuthorizer)
        authorizationEngine.registerBiometricAuthorizer(androidBiometricAuthorizer)
        pluginHostManager.start()
    }
}
