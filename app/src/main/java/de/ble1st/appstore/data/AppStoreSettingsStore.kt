package de.ble1st.appstore.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "appstore_settings")

data class AppStoreSettings(
    val serverUrl: String = "",
)

/**
 * Persistiert nur die Server-Adresse für den späteren Katalog-Abruf (siehe [CatalogRepository]).
 * Es findet noch keine Netzwerkanfrage statt – die URL wird aktuell ausschließlich gespeichert.
 */
class AppStoreSettingsStore(private val context: Context) {
    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
    }

    val settings: Flow<AppStoreSettings> = context.dataStore.data.map { prefs ->
        AppStoreSettings(serverUrl = prefs[Keys.SERVER_URL].orEmpty())
    }

    suspend fun setServerUrl(url: String) {
        context.dataStore.edit { it[Keys.SERVER_URL] = url }
    }
}
