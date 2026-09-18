package de.ble1st.appstore.ui.catalog

import android.app.Application
import android.content.pm.PackageManager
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

sealed class AppStatus {
    object NotInstalled : AppStatus()
    object Installed : AppStatus()
    object UpdateAvailable : AppStatus()
    data class Installing(val progress: Float) : AppStatus()
}

data class CatalogUiState(
    val serverUrl: String = "",
    val loading: Boolean = false,
    val entries: List<CatalogEntry> = emptyList(),
    val appStatuses: Map<String, AppStatus> = emptyMap(),
    val error: String? = null,
)

class CatalogViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AppStoreApp
    private val _uiState = MutableStateFlow(CatalogUiState())
    val uiState: StateFlow<CatalogUiState> = _uiState.asStateFlow()

    init {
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
            result.onSuccess { entries -> 
                _uiState.update { it.copy(loading = false, entries = entries) }
                updateAppStatuses(entries)
            }
            result.onFailure { e -> _uiState.update { it.copy(loading = false, error = e.message) } }
        }
    }

    private fun updateAppStatuses(entries: List<CatalogEntry>) {
        val pm = getApplication<Application>().packageManager
        val statuses = mutableMapOf<String, AppStatus>()
        
        for (entry in entries) {
            // Keep installing state if it's currently installing
            val currentStatus = _uiState.value.appStatuses[entry.packageName]
            if (currentStatus is AppStatus.Installing) {
                statuses[entry.packageName] = currentStatus
                continue
            }
            
            try {
                val packageInfo = pm.getPackageInfo(entry.packageName, 0)
                if (packageInfo.longVersionCode < entry.versionCode) {
                    statuses[entry.packageName] = AppStatus.UpdateAvailable
                } else {
                    statuses[entry.packageName] = AppStatus.Installed
                }
            } catch (e: PackageManager.NameNotFoundException) {
                statuses[entry.packageName] = AppStatus.NotInstalled
            }
        }
        
        _uiState.update { it.copy(appStatuses = statuses) }
    }

    fun installOrUpdateApp(entry: CatalogEntry) {
        _uiState.update { 
            val newStatuses = it.appStatuses.toMutableMap()
            newStatuses[entry.packageName] = AppStatus.Installing(0f)
            it.copy(appStatuses = newStatuses)
        }
        
        viewModelScope.launch {
            try {
                // We'd actually get progress here if we could. Let's just simulate indeterminate for now.
                // In AppInstaller we use standard stream, we could update it, but let's stick to basics.
                app.appInstaller.installApp(entry)
                // When done, broadcast receiver triggers, but for now we'll just refresh
            } catch (e: Exception) {
                // handle error
            } finally {
                // Check actual status after install
                val entries = _uiState.value.entries
                updateAppStatuses(entries)
            }
        }
    }
    
    fun updateAll() {
        val updatableEntries = _uiState.value.entries.filter { 
            _uiState.value.appStatuses[it.packageName] is AppStatus.UpdateAvailable 
        }
        
        for (entry in updatableEntries) {
            installOrUpdateApp(entry)
        }
    }

    fun openApp(packageName: String) {
        val pm = getApplication<Application>().packageManager
        val intent = pm.getLaunchIntentForPackage(packageName)
        if (intent != null) {
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            getApplication<Application>().startActivity(intent)
        }
    }
}
