package de.ble1st.appstore.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "appstore_settings")

data class AppStoreSettings(
    val serverUrl: String = "",
    val autoUpdate: Boolean = true,
)

/**
 * Persistiert die Server-Adresse für den Katalog-Abruf (siehe [CatalogRepository]) und ob
 * installierte Apps nach einem Katalog-Abruf ohne weiteres Zutun aktualisiert werden
 * ([CatalogViewModel.maybeAutoUpdate]). Zeitstempel und Zwischenspeicher des Katalogs liegen
 * getrennt davon im Repository.
 */
class AppStoreSettingsStore(private val context: Context) {
    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val AUTO_UPDATE = booleanPreferencesKey("auto_update")
    }

    val settings: Flow<AppStoreSettings> = context.dataStore.data.map { prefs ->
        AppStoreSettings(
            serverUrl = prefs[Keys.SERVER_URL].orEmpty(),
            autoUpdate = prefs[Keys.AUTO_UPDATE] ?: true,
        )
    }

    suspend fun setServerUrl(url: String) {
        context.dataStore.edit { it[Keys.SERVER_URL] = url }
    }

    suspend fun setAutoUpdate(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_UPDATE] = enabled }
    }
}
