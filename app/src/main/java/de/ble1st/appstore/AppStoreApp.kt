package de.ble1st.appstore

import android.app.Application
import de.ble1st.appstore.data.AppInstaller
import de.ble1st.appstore.data.AppSigner
import de.ble1st.appstore.data.AppStoreSettingsStore
import de.ble1st.appstore.data.CatalogRepository
import de.ble1st.appstore.data.ReleaseCatalogSource

class AppStoreApp : Application() {
    val settingsStore by lazy { AppStoreSettingsStore(this) }
    val catalogRepository by lazy { CatalogRepository(this) }
    val releaseCatalogSource by lazy { ReleaseCatalogSource(AppSigner.selfSha256(this)) }
    val appInstaller by lazy { AppInstaller(this) }
}
