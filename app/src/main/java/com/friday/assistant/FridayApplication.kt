package com.friday.assistant

import android.app.Application
import com.friday.assistant.core.diagnostics.FridayCrashHandler
import com.friday.assistant.plugins.PluginHostManager
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class FridayApplication : Application() {

    @Inject
    lateinit var pluginHostManager: PluginHostManager

    @Inject
    lateinit var crashHandler: FridayCrashHandler

    override fun onCreate() {
        super.onCreate()
        crashHandler.install(appVersion = BuildConfig.VERSION_NAME)
        pluginHostManager.start()
    }
}
