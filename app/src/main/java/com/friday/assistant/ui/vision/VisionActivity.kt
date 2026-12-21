package com.friday.assistant.ui.vision

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.assistant.ui.theme.FridayTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class VisionActivity : ComponentActivity() {
    private val model: VisionViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Consent Intents and raw visual state are deliberately never restored after recreation.
        if (savedInstanceState != null) model.clear()
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            FridayTheme(themeMode = state.themeMode) { VisionScreen(model, onClose = ::finish) }
        }
    }

    override fun onStop() {
        model.onBackground()
        super.onStop()
    }
}
