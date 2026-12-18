package de.ble1st.appstore.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.ble1st.appstore.AppStoreApp
import de.ble1st.appstore.data.ApkVerification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val serverUrl: String = "",
    val saved: Boolean = false,
    val autoUpdate: Boolean = true,
) {
    /** Leer ist erlaubt (kein Server); sonst nur https:// – siehe ApkVerification.requireHttpsUrl. */
    val urlValid: Boolean
        get() = serverUrl.isBlank() || runCatching { ApkVerification.requireHttpsUrl(serverUrl.trim()) }.isSuccess
}

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AppStoreApp
    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            app.settingsStore.settings.collect { settings ->
                _uiState.update { it.copy(serverUrl = settings.serverUrl, autoUpdate = settings.autoUpdate) }
            }
        }
    }

    fun updateServerUrl(url: String) {
        _uiState.update { it.copy(serverUrl = url, saved = false) }
    }

    fun setAutoUpdate(enabled: Boolean) {
        _uiState.update { it.copy(autoUpdate = enabled) }
        viewModelScope.launch { app.settingsStore.setAutoUpdate(enabled) }
    }

    fun save() {
        val state = _uiState.value
        if (!state.urlValid) return
        val url = state.serverUrl.trim()
        viewModelScope.launch {
            app.settingsStore.setServerUrl(url)
            _uiState.update { it.copy(saved = true) }
        }
    }
}
