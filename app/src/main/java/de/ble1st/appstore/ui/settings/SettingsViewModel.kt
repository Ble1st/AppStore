package de.ble1st.appstore.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.ble1st.appstore.AppStoreApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val serverUrl: String = "",
    val saved: Boolean = false,
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AppStoreApp
    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            app.settingsStore.settings.collect { settings ->
                _uiState.update { it.copy(serverUrl = settings.serverUrl) }
            }
        }
    }

    fun updateServerUrl(url: String) {
        _uiState.update { it.copy(serverUrl = url, saved = false) }
    }

    fun save() {
        val url = _uiState.value.serverUrl
        viewModelScope.launch {
            app.settingsStore.setServerUrl(url)
            _uiState.update { it.copy(saved = true) }
        }
    }
}
