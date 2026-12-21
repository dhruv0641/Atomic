package com.friday.assistant.ui.automations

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
class AutomationsActivity : ComponentActivity() {
    private val viewModel: AutomationsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by viewModel.state.collectAsStateWithLifecycle()
            FridayTheme(themeMode = state.themeMode) {
                AutomationsScreen(viewModel = viewModel, onClose = ::finish)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshExactAlarmAccess()
    }
}
