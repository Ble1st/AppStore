package de.ble1st.appstore

import android.app.Application
import de.ble1st.appstore.data.AppInstaller
import de.ble1st.appstore.data.AppStoreSettingsStore
import de.ble1st.appstore.data.CatalogRepository

class AppStoreApp : Application() {
    val settingsStore by lazy { AppStoreSettingsStore(this) }
    val catalogRepository by lazy { CatalogRepository(this) }
    val appInstaller by lazy { AppInstaller(this) }
}
