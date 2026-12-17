package com.friday.assistant

import android.app.Application
import com.friday.assistant.plugins.PluginHostManager
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class FridayApplication : Application() {

    @Inject
    lateinit var pluginHostManager: PluginHostManager

    override fun onCreate() {
        super.onCreate()
        pluginHostManager.start()
    }
}
