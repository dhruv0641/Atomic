package com.friday.assistant.ui.automations

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.assistant.core.automation.*
import com.friday.assistant.settings.SettingsRepository
import com.friday.assistant.settings.ThemeMode
import com.friday.assistant.system.automation.AutomationScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AutomationsUiState(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val privateMode: Boolean = false,
    val automationsSuspended: Boolean = false,
    val exactAlarmAccess: Boolean = false,
    val rules: List<AutomationRule> = emptyList(),
    val runsByRule: Map<String, List<AutomationRun>> = emptyMap(),
    val expandedRuleId: String? = null,
    val draftInput: String = "",
    val selectedPdfTreeUri: String? = null,
    val preview: AutomationParsedPreview? = null,
    val parseError: String? = null,
    val statusMessage: String? = null,
    val pendingDelete: AutomationRule? = null,
    val busy: Boolean = false
)

@HiltViewModel
class AutomationsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AutomationStore,
    private val settings: SettingsRepository,
    private val scheduler: AutomationScheduler
) : ViewModel() {

    private val _state = MutableStateFlow(AutomationsUiState())
    val state: StateFlow<AutomationsUiState> = _state.asStateFlow()

    init {
        refreshExactAlarmAccess()
        viewModelScope.launch {
            combine(settings.settings, store.observeRules()) { cfg, rules -> cfg to rules }
                .collect { (cfg, rules) ->
                    _state.update { current ->
                        val privateActivated = !current.privateMode && cfg.privateMode
                        current.copy(
                            themeMode = cfg.themeMode,
                            privateMode = cfg.privateMode,
                            automationsSuspended = cfg.automationsSuspended,
                            exactAlarmAccess = scheduler.canUseExactAlarms(),
                            rules = rules,
                            preview = if (privateActivated) null else current.preview,
                            pendingDelete = if (privateActivated) null else current.pendingDelete,
                            draftInput = if (privateActivated) "" else current.draftInput
                        )
                    }
                }
        }
    }

    fun refreshExactAlarmAccess() {
        _state.update { it.copy(exactAlarmAccess = scheduler.canUseExactAlarms()) }
    }

    fun onDraftInputChanged(text: String) {
        _state.update { it.copy(draftInput = text.take(400), preview = null, parseError = null, statusMessage = null) }
    }

    fun onPdfFolderSelected(uri: Uri?) {
        if (uri == null) return
        val allowed = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents")
        if (uri.scheme != "content" || uri.authority !in allowed || !DocumentsContract.isTreeUri(uri)) {
            _state.update { it.copy(statusMessage = "Please choose a local Downloads or Storage folder.") }
            return
        }
        val persisted = runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        }.getOrDefault(false)
        if (!persisted) {
            _state.update { it.copy(statusMessage = "Could not persist read permission for that folder.") }
            return
        }
        _state.update { it.copy(selectedPdfTreeUri = uri.toString(), statusMessage = "Local folder selected.") }
        if (_state.value.preview != null) previewDraft()
    }

    fun previewDraft() {
        val current = _state.value
        if (current.privateMode) {
            _state.update { it.copy(parseError = "Exit Private Mode to create automations.", preview = null) }
            return
        }
        when (val result = AutomationWorkflowParser.parse(
            input = current.draftInput,
            selectedPdfTreeUri = current.selectedPdfTreeUri
        )) {
            is AutomationParseResult.Preview -> _state.update {
                it.copy(preview = result.preview, parseError = null, statusMessage = null)
            }
            is AutomationParseResult.Unparsed -> _state.update {
                it.copy(preview = null, parseError = result.reason, statusMessage = null)
            }
        }
    }

    fun dismissPreview() {
        _state.update { it.copy(preview = null, parseError = null) }
    }

    fun confirmAndSaveDraft(expectedDigest: String) {
        val current = _state.value
        val preview = current.preview ?: return
        if (current.privateMode) {
            _state.update { it.copy(statusMessage = "Private Mode blocks saving automations.", preview = null) }
            return
        }
        if (preview.confirmationDigest != expectedDigest) {
            _state.update { it.copy(statusMessage = "Draft changed; please preview again.") }
            return
        }
        if (!preview.canSave) {
            _state.update { it.copy(statusMessage = preview.validationErrors.firstOrNull() ?: "Draft is invalid.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            when (val result = store.saveDraft(preview.draft)) {
                is AutomationWriteResult.Saved -> {
                    _state.update {
                        it.copy(
                            busy = false,
                            draftInput = "",
                            preview = null,
                            parseError = null,
                            selectedPdfTreeUri = null,
                            statusMessage = "Saved \"${result.rule.title}\" as disabled draft. Toggle it on to activate."
                        )
                    }
                    runCatching { scheduler.reconcile() }
                }
                is AutomationWriteResult.Rejected -> _state.update {
                    it.copy(busy = false, statusMessage = result.reason)
                }
                AutomationWriteResult.Conflict -> _state.update {
                    it.copy(busy = false, statusMessage = "Could not save due to a concurrent update.")
                }
            }
        }
    }

    fun setRuleEnabled(rule: AutomationRule, enabled: Boolean) {
        if (_state.value.privateMode) {
            _state.update { it.copy(statusMessage = "Exit Private Mode to change automations.") }
            return
        }
        viewModelScope.launch {
            when (val result = store.setEnabled(rule.id, rule.instanceId, enabled, rule.revision)) {
                is AutomationWriteResult.Saved -> {
                    runCatching { scheduler.reconcile() }
                    _state.update {
                        it.copy(statusMessage = if (enabled) "Enabled \"${rule.title}\"." else "Paused \"${rule.title}\".")
                    }
                }
                is AutomationWriteResult.Rejected -> _state.update { it.copy(statusMessage = result.reason) }
                AutomationWriteResult.Conflict -> _state.update { it.copy(statusMessage = "Rule changed; try again.") }
            }
        }
    }

    fun toggleEmergencySuspend() {
        val next = !_state.value.automationsSuspended
        viewModelScope.launch {
            settings.update { it.copy(automationsSuspended = next) }
            runCatching { scheduler.reconcile() }
            _state.update {
                it.copy(statusMessage = if (next) "All automations suspended." else "Automations resumed.")
            }
        }
    }

    fun toggleHistory(ruleId: String) {
        val expand = _state.value.expandedRuleId != ruleId
        _state.update { it.copy(expandedRuleId = if (expand) ruleId else null) }
        if (expand) {
            viewModelScope.launch {
                val runs = store.recentRuns(ruleId, limit = 20)
                _state.update { it.copy(runsByRule = it.runsByRule + (ruleId to runs)) }
            }
        }
    }

    fun requestDelete(rule: AutomationRule) {
        _state.update { it.copy(pendingDelete = rule) }
    }

    fun cancelDelete() {
        _state.update { it.copy(pendingDelete = null) }
    }

    fun confirmDelete() {
        val target = _state.value.pendingDelete ?: return
        _state.update { it.copy(pendingDelete = null) }
        viewModelScope.launch {
            val deleted = store.deleteRule(target.id, target.instanceId, target.revision)
            runCatching { scheduler.reconcile() }
            _state.update {
                it.copy(
                    statusMessage = if (deleted) "Deleted \"${target.title}\"." else "Could not delete rule (it may have changed)."
                )
            }
        }
    }

    fun dismissMessage() {
        _state.update { it.copy(statusMessage = null) }
    }
}
