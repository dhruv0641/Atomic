package com.friday.assistant.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.friday.assistant.core.intelligence.*
import com.friday.assistant.providers.DeviceCapabilityProbe
import com.friday.assistant.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LocalIntelligenceUiState(
    val hardware: DeviceHardwareSnapshot? = null,
    val operatingMode: OperatingMode = OperatingMode.BALANCED,
    val modelPath: String = "",
    val backend: LocalBackendType = LocalBackendType.CPU,
    val loaded: Boolean = false,
    val activeBackend: LocalBackendType? = null,
    val localOnlyEnforced: Boolean = false,
    val preferLocal: Boolean = true,
    val busy: Boolean = false,
    val statusNote: String? = null
)

@HiltViewModel
class LocalIntelligenceViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val probe: DeviceCapabilityProbe,
    private val backend: LocalInferenceBackend,
    private val settings: SettingsRepository
) : ViewModel() {
    private val governor = ResourceGovernor()
    private val _state = MutableStateFlow(LocalIntelligenceUiState())
    val state: StateFlow<LocalIntelligenceUiState> = _state.asStateFlow()

    init {
        refreshHardware()
        viewModelScope.launch {
            settings.settings.collect { cfg ->
                val selected = runCatching { LocalBackendType.valueOf(cfg.routeBudget.localModelBackend) }
                    .getOrDefault(LocalBackendType.CPU)
                _state.update {
                    it.copy(
                        modelPath = cfg.routeBudget.localModelPath,
                        backend = selected,
                        localOnlyEnforced = cfg.routeBudget.localOnlyPrivacyEnforced,
                        preferLocal = cfg.routeBudget.preferLocalRoutesWhenAvailable,
                        loaded = backend.isLoaded,
                        activeBackend = backend.activeBackendType
                    )
                }
            }
        }
    }

    fun refreshHardware() {
        val hw = probe.snapshot()
        val mode = governor.computeOperatingMode(hw, modelLoaded = backend.isLoaded)
        _state.update {
            it.copy(
                hardware = hw,
                operatingMode = mode,
                loaded = backend.isLoaded,
                activeBackend = backend.activeBackendType
            )
        }
    }

    fun onModelPathChanged(path: String) {
        _state.update { it.copy(modelPath = path, statusNote = null) }
    }

    fun saveConfig(path: String, selectedBackend: LocalBackendType) {
        viewModelScope.launch {
            settings.update {
                it.copy(
                    routeBudget = it.routeBudget.copy(
                        localModelPath = path.trim(),
                        localModelBackend = selectedBackend.name
                    )
                )
            }
            _state.update { it.copy(statusNote = "Saved local model configuration.") }
        }
    }

    fun toggleLocalOnly(enabled: Boolean) {
        viewModelScope.launch {
            settings.update {
                it.copy(routeBudget = it.routeBudget.copy(localOnlyPrivacyEnforced = enabled))
            }
        }
    }

    fun loadModel() {
        val current = _state.value
        val path = current.modelPath.trim()
        val validationError = LocalModelCatalog.validateLocalModelPath(path)
        if (validationError != null) {
            _state.update { it.copy(statusNote = validationError) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, statusNote = "Loading local model off the main thread…") }
            val result = backend.load(path, current.backend, context.cacheDir.absolutePath)
            _state.update {
                it.copy(
                    busy = false,
                    loaded = backend.isLoaded,
                    activeBackend = backend.activeBackendType,
                    statusNote = result.fold(
                        onSuccess = { "Loaded on ${backend.activeBackendType?.label ?: current.backend.label}." },
                        onFailure = { err -> err.message ?: "Failed to load local model." }
                    )
                )
            }
            refreshHardware()
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            backend.unload()
            _state.update {
                it.copy(
                    busy = false,
                    loaded = false,
                    activeBackend = null,
                    statusNote = "Local model unloaded from memory."
                )
            }
            refreshHardware()
        }
    }
}

@Composable
fun LocalIntelligenceCard(
    viewModel: LocalIntelligenceViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("local_intelligence_card"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Local Intelligence (LiteRT-LM)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Mode: ${state.operatingMode.label} · ${if (state.loaded) "Loaded (${state.activeBackend?.label})" else "Unloaded"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = viewModel::refreshHardware) {
                    Text("Refresh")
                }
            }

            state.hardware?.let { hw ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            "SoC: ${hw.socModel.ifBlank { hw.deviceModel }} · ${hw.cpuCores} cores · ${hw.abiList.joinToString()}",
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            "RAM: ${hw.availableRamMb} MB free / ${hw.totalRamMb} MB · Storage free: ${hw.freeStorageMb} MB",
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            "Compute: OpenCL=${if (hw.hasOpenClLibrary) "yes" else "no"} · Vulkan=${if (hw.hasVulkanCompute) "yes" else "no"} · QNN=${if (hw.hasQnnLibrary) "yes" else "no"} · Thermal=${hw.thermalStatus}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Enforce local-only privacy", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = state.localOnlyEnforced,
                    onCheckedChange = viewModel::toggleLocalOnly
                )
            }

            OutlinedTextField(
                value = state.modelPath,
                onValueChange = viewModel::onModelPathChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("local_model_path_input"),
                label = { Text("External .litertlm model path") },
                placeholder = { Text("/data/user/0/com.friday.assistant/files/Qwen3-0.6B.litertlm") },
                singleLine = true
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.backend == LocalBackendType.CPU,
                    onClick = { viewModel.saveConfig(state.modelPath, LocalBackendType.CPU) },
                    label = { Text("CPU") }
                )
                FilterChip(
                    selected = state.backend == LocalBackendType.GPU,
                    onClick = { viewModel.saveConfig(state.modelPath, LocalBackendType.GPU) },
                    label = { Text("GPU") }
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        viewModel.saveConfig(state.modelPath, state.backend)
                        viewModel.loadModel()
                    },
                    enabled = !state.busy && state.modelPath.isNotBlank()
                ) {
                    Text(if (state.busy) "Loading…" else "Load model")
                }
                OutlinedButton(
                    onClick = viewModel::unloadModel,
                    enabled = !state.busy && state.loaded
                ) {
                    Text("Unload")
                }
            }

            state.statusNote?.let { note ->
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Text(
                "Models are never bundled in the APK. Push a .litertlm file from litert-community (e.g. Qwen3-0.6B or Gemma 4 E2B) to app files storage to benchmark locally.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
