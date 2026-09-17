package de.ble1st.appstore.ui.catalog

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.ble1st.appstore.AppStoreApp
import de.ble1st.appstore.data.CatalogEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CatalogUiState(
    val serverUrl: String = "",
    val loading: Boolean = false,
    val entries: List<CatalogEntry> = emptyList(),
    val error: String? = null,
)

class CatalogViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AppStoreApp
    private val _uiState = MutableStateFlow(CatalogUiState())
    val uiState: StateFlow<CatalogUiState> = _uiState.asStateFlow()

    init {
        // Abruf hängt am tatsächlich geladenen Wert statt am leeren Initialzustand der UI – sonst
        // zwei Abrufe beim Start und ein weiterer bei jeder Rückkehr auf den Bildschirm.
        viewModelScope.launch {
            app.settingsStore.settings
                .map { it.serverUrl }
                .distinctUntilChanged()
                .collect { url ->
                    _uiState.update { it.copy(serverUrl = url) }
                    refresh()
                }
        }
    }

    fun refresh() {
        val url = _uiState.value.serverUrl
        _uiState.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val result = app.catalogRepository.getCatalog(url)
            result.onSuccess { entries -> _uiState.update { it.copy(loading = false, entries = entries) } }
            result.onFailure { e -> _uiState.update { it.copy(loading = false, error = e.message) } }
        }
    }
}
