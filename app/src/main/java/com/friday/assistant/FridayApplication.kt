package com.friday.assistant

import android.app.Application
import com.friday.assistant.core.diagnostics.FridayCrashHandler
import com.friday.assistant.core.safety.AuthorizationEngine
import com.friday.assistant.plugins.PluginHostManager
import com.friday.assistant.system.AndroidBiometricAuthorizer
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.migration.CustomInject
import dagger.hilt.android.migration.CustomInjection
import javax.inject.Inject

@CustomInject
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

    @Inject
    lateinit var screenControlTool: com.friday.assistant.tools.core.ScreenControlTool

    @Inject
    lateinit var voiceScreenCaptureCoordinator: com.friday.assistant.system.VoiceScreenCaptureCoordinator

    override fun onCreate() {
        super.onCreate()
        // Isolated document workers have no app storage/network permissions and must
        // not construct the main process graph, plugins or crash-log persistence.
        if (android.os.Process.isIsolated()) return
        CustomInjection.inject(this)
        crashHandler.install(appVersion = BuildConfig.VERSION_NAME)
        registerActivityLifecycleCallbacks(androidBiometricAuthorizer)
        authorizationEngine.registerBiometricAuthorizer(androidBiometricAuthorizer)
        screenControlTool.visionCaptureHandler = voiceScreenCaptureCoordinator
        pluginHostManager.start()
        val automation = dagger.hilt.android.EntryPointAccessors.fromApplication(this,
            com.friday.assistant.system.automation.AutomationDependencies::class.java)
        automation.scheduler().start()
        automation.events().start()
    }
}
