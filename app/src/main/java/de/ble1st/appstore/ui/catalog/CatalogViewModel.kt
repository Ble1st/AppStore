package de.ble1st.appstore.ui.catalog

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.ble1st.appstore.AppStoreApp
import de.ble1st.appstore.R
import de.ble1st.appstore.data.AppSigner
import de.ble1st.appstore.data.CatalogEntry
import de.ble1st.appstore.data.CatalogException
import de.ble1st.appstore.data.CatalogFormatException
import de.ble1st.appstore.data.CatalogKeyMissingException
import de.ble1st.appstore.data.CatalogReplayException
import de.ble1st.appstore.data.CatalogSignatureException
import de.ble1st.appstore.data.CatalogSnapshot
import de.ble1st.appstore.data.CatalogTransportException
import de.ble1st.appstore.data.InstallEvents
import de.ble1st.appstore.data.InstallResult
import de.ble1st.appstore.data.InstallTargetPolicy
import de.ble1st.appstore.data.SignerRejection
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed class AppStatus {
    object NotInstalled : AppStatus()
    object Installed : AppStatus()
    object UpdateAvailable : AppStatus()
    object Queued : AppStatus()
    object Installing : AppStatus()
}

/** Einmalige Meldung für die Snackbar; [id] unterscheidet zwei gleichlautende Meldungen. */
data class UserMessage(@StringRes val textRes: Int, val arg: String? = null, val id: Long = System.nanoTime())

/** Warum die Liste leer ist – die leere Ansicht erklärt es, statt nur „nichts da“ zu zeigen. */
enum class CatalogNotice { NONE, NO_SERVER, NO_KEY, NOT_LOADED }

/** Woher die Einträge stammen: signierter Server-Katalog oder die Releases der Repos selbst. */
enum class CatalogSource { SERVER, RELEASES }

data class CatalogUiState(
    val serverUrl: String = "",
    val loading: Boolean = false,
    val entries: List<CatalogEntry> = emptyList(),
    /** Signierter Zeitstempel (Unix-Sekunden) des angezeigten Katalogs, 0 = keiner. */
    val catalogTimestamp: Long = 0,
    /** true, solange nur der Zwischenspeicher angezeigt wird (letzter Abruf fehlgeschlagen/ausstehend). */
    val fromCache: Boolean = false,
    val notice: CatalogNotice = CatalogNotice.NONE,
    /** Ohne Server-Adresse fragt der Store die GitHub-Releases der Ziele selbst ab. */
    val source: CatalogSource = CatalogSource.SERVER,
    val appStatuses: Map<String, AppStatus> = emptyMap(),
    /** Installierte Version je Paket (versionName), sofern für diese App sichtbar. */
    val installedVersions: Map<String, String> = emptyMap(),
    /**
     * Pakete, die in dieser Sitzung von diesem Store installiert wurden und dabei Hash- und
     * Signierer-Prüfung bestanden haben. Nur für diese wird die „Geprüft“-Kennzeichnung gezeigt –
     * früher stand „Cryptographically Verified“ fest an jedem Eintrag, noch bevor irgendetwas
     * geprüft war.
     */
    val verifiedPackages: Set<String> = emptySet(),
    /**
     * Einträge, deren Signatur nicht zur Policy der Installationsziele passt (siehe
     * [InstallTargetPolicy]). Sie bleiben sichtbar, sind aber nicht installierbar – eine still
     * verschwundene App wäre schlimmer als eine sichtbar gesperrte.
     */
    val signerRejections: Map<String, SignerRejection> = emptyMap(),
    val message: UserMessage? = null,
)

class CatalogViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AppStoreApp
    private val _uiState = MutableStateFlow(CatalogUiState())
    val uiState: StateFlow<CatalogUiState> = _uiState.asStateFlow()

    /** Installationen laufen strikt nacheinander – parallele Sessions bringen nur Dialog-Chaos. */
    private val installMutex = Mutex()

    /** Laufende Nummer jedes erfolgreichen Ladens – verhindert doppelte Auto-Updates. */
    private var loadGeneration = 0L

    /** Ladevorgang, für den zuletzt automatisch aktualisiert wurde. */
    private var autoUpdateDoneFor = -1L

    init {
        viewModelScope.launch {
            app.settingsStore.settings
                .map { it.serverUrl }
                .distinctUntilChanged()
                .collect { url ->
                    // Erst den geprüften Zwischenspeicher zeigen (offline nutzbar), dann neu laden.
                    val cached = app.catalogRepository.loadCached(url)
                    val quelle = if (url.isBlank()) CatalogSource.RELEASES else CatalogSource.SERVER
                    _uiState.update {
                        if (cached != null) it.copy(serverUrl = url, source = quelle).withSnapshot(cached)
                        else it.copy(serverUrl = url, source = quelle, entries = emptyList(), catalogTimestamp = 0, fromCache = false)
                    }
                    if (cached != null) updateAppStatuses()
                    refresh()
                }
        }
    }

    fun refresh() {
        val url = _uiState.value.serverUrl
        if (url.isBlank()) {
            refreshFromReleases()
            return
        }
        _uiState.update { it.copy(source = CatalogSource.SERVER) }
        if (!app.catalogRepository.hasPublicKey) {
            Log.w(TAG, "Kein Katalog-Schlüssel eingebaut – Katalog bleibt leer")
            _uiState.update { it.copy(loading = false, entries = emptyList(), notice = CatalogNotice.NO_KEY) }
            return
        }
        // Mit Zwischenspeicher bleibt die Liste stehen; der Spinner ersetzt sie nur, wenn nichts da ist.
        _uiState.update { it.copy(loading = it.entries.isEmpty()) }
        viewModelScope.launch {
            val result = app.catalogRepository.refresh(url)
            result.onSuccess { snapshot ->
                _uiState.update { it.copy(loading = false).withSnapshot(snapshot) }
                updateAppStatuses()
                maybeAutoUpdate(++loadGeneration)
            }
            result.onFailure { e ->
                Log.e(TAG, "Katalog konnte nicht geladen werden", e)
                _uiState.update {
                    it.copy(
                        loading = false,
                        notice = if (it.entries.isEmpty()) CatalogNotice.NOT_LOADED else CatalogNotice.NONE,
                        message = messageFor(e),
                    )
                }
            }
        }
    }

    /**
     * Ohne Server-Adresse ist die Quelle GitHub: Der Store fragt jedes Installationsziel nach
     * seinem neuesten Release und zeigt die APK daraus an. Geprüft wird genauso streng wie beim
     * Server-Katalog (SHA-256 und Größe aus dem Asset-Digest, Signierer aus der Policy).
     */
    private fun refreshFromReleases() {
        _uiState.update { it.copy(loading = it.entries.isEmpty(), notice = CatalogNotice.NONE, source = CatalogSource.RELEASES) }
        viewModelScope.launch {
            val result = app.releaseCatalogSource.load()
            result.onSuccess { snapshot ->
                _uiState.update {
                    it.copy(
                        loading = false,
                        entries = snapshot.entries,
                        catalogTimestamp = 0,
                        fromCache = false,
                        source = CatalogSource.RELEASES,
                        notice = if (snapshot.entries.isEmpty()) CatalogNotice.NOT_LOADED else CatalogNotice.NONE,
                        message = if (snapshot.entries.isEmpty()) {
                            UserMessage(R.string.error_releases_empty, snapshot.skipped.size.toString())
                        } else {
                            null
                        },
                    )
                }
                Log.i(TAG, "Releases geladen: ${snapshot.entries.size} Einträge, ${snapshot.skipped.size} übersprungen")
                updateAppStatuses()
                maybeAutoUpdate(++loadGeneration)
            }
            result.onFailure { e ->
                Log.e(TAG, "Releases konnten nicht geladen werden", e)
                _uiState.update {
                    it.copy(
                        loading = false,
                        entries = if (it.source == CatalogSource.RELEASES) emptyList() else it.entries,
                        notice = CatalogNotice.NOT_LOADED,
                        message = UserMessage(R.string.error_releases, e.message.orEmpty()),
                    )
                }
            }
        }
    }

    private fun CatalogUiState.withSnapshot(snapshot: CatalogSnapshot) = copy(
        entries = snapshot.entries,
        catalogTimestamp = snapshot.timestamp,
        fromCache = snapshot.fromCache,
        notice = CatalogNotice.NONE,
    )

    /** Ablehnungsgründe sichtbar unterscheiden – „Signatur ungültig“ ist etwas anderes als „offline“. */
    private fun messageFor(e: Throwable): UserMessage = when (e) {
        is CatalogKeyMissingException -> UserMessage(R.string.error_catalog_no_key)
        is CatalogSignatureException -> UserMessage(R.string.error_catalog_signature)
        is CatalogReplayException -> UserMessage(R.string.error_catalog_replay)
        is CatalogFormatException -> UserMessage(R.string.error_catalog_format, e.message.orEmpty())
        is CatalogTransportException -> UserMessage(R.string.error_catalog, e.message.orEmpty())
        is CatalogException -> UserMessage(R.string.error_catalog, e.message.orEmpty())
        else -> UserMessage(R.string.error_catalog, e.message.orEmpty())
    }

    /** Wird auch beim Zurückkehren in die App aufgerufen, damit extern (de)installierte Apps stimmen. */
    fun updateAppStatuses() {
        val pm = getApplication<Application>().packageManager
        val statuses = mutableMapOf<String, AppStatus>()
        val versions = mutableMapOf<String, String>()
        val current = _uiState.value

        for (entry in current.entries) {
            val currentStatus = current.appStatuses[entry.packageName]
            if (currentStatus is AppStatus.Installing || currentStatus is AppStatus.Queued) {
                statuses[entry.packageName] = currentStatus
                continue
            }
            try {
                val packageInfo = pm.getPackageInfo(entry.packageName, 0)
                val versionCode = PackageInfoCompat.getLongVersionCode(packageInfo)
                val installiert = packageInfo.versionName ?: versionCode.toString()
                versions[entry.packageName] = installiert
                // Ohne Versionscode im Eintrag (GitHub-Release ohne Angabe in den Notizen)
                // entscheidet der Versionsname; die APK selbst prüft der Installer.
                val aktuell = if (entry.versionCode > 0) {
                    versionCode >= entry.versionCode
                } else {
                    installiert == entry.versionName
                }
                statuses[entry.packageName] = if (aktuell) AppStatus.Installed else AppStatus.UpdateAvailable
            } catch (e: PackageManager.NameNotFoundException) {
                statuses[entry.packageName] = AppStatus.NotInstalled
            }
        }

        // Der eigene Fingerabdruck wird bei jedem Durchlauf neu gelesen: Er ändert sich nur mit
        // einem neuen Store-Zertifikat, und genau dann soll nichts Altes mehr installierbar sein.
        val appStoreSigner = AppSigner.selfSha256(getApplication<Application>())
        val rejections = current.entries.mapNotNull { entry ->
            InstallTargetPolicy.rejectionFor(entry, appStoreSigner)?.let { entry.packageName to it }
        }.toMap()

        _uiState.update {
            it.copy(appStatuses = statuses, installedVersions = versions, signerRejections = rejections)
        }
    }

    /**
     * Automatisches Aktualisieren: nach einem frischen Katalog-Abruf werden alle installierten Apps
     * mit neuerer Version nacheinander installiert – je Katalogstand einmal. Android zeigt dabei
     * seinen eigenen Bestätigungsdialog, außer der Store ist Geräteverwalter; das ist die Grenze
     * ohne Systemprivilegien, nicht der fehlende Wille dazu.
     */
    private suspend fun maybeAutoUpdate(generation: Long) {
        if (generation <= autoUpdateDoneFor) return
        // Direkt aus den Einstellungen lesen statt aus einem zweiten Collector: der könnte beim
        // ersten Katalog-Abruf noch nicht gelaufen sein und das Update stillschweigend auslassen.
        if (!app.settingsStore.settings.first().autoUpdate) return
        val state = _uiState.value
        val updatable = state.entries.filter {
            state.appStatuses[it.packageName] is AppStatus.UpdateAvailable &&
                it.packageName !in state.signerRejections
        }
        if (updatable.isEmpty()) return
        autoUpdateDoneFor = generation
        Log.i(TAG, "Automatisches Update: ${updatable.size} Apps aus Ladevorgang $generation")
        installAll(updatable)
    }

    fun installOrUpdateApp(entry: CatalogEntry) {
        val rejection = _uiState.value.signerRejections[entry.packageName]
        if (rejection != null) {
            _uiState.update { it.copy(message = UserMessage(R.string.install_blocked, entry.displayName)) }
            return
        }
        setStatus(entry.packageName, AppStatus.Queued)
        viewModelScope.launch { installQueued(entry) }
    }

    /** Alle verfügbaren Updates – nacheinander, jedes erst nach dem Ergebnis des vorherigen. */
    fun updateAll() {
        val state = _uiState.value
        installAll(
            state.entries.filter {
                state.appStatuses[it.packageName] is AppStatus.UpdateAvailable &&
                    it.packageName !in state.signerRejections
            }
        )
    }

    private fun installAll(entries: List<CatalogEntry>) {
        entries.forEach { setStatus(it.packageName, AppStatus.Queued) }
        viewModelScope.launch {
            for (entry in entries) installQueued(entry)
        }
    }

    private suspend fun installQueued(entry: CatalogEntry) = installMutex.withLock {
        setStatus(entry.packageName, AppStatus.Installing)
        val message = try {
            val sessionId = app.appInstaller.installApp(entry)
            when (val result = InstallEvents.awaitResult(sessionId)) {
                is InstallResult.Success -> {
                    _uiState.update { it.copy(verifiedPackages = it.verifiedPackages + entry.packageName) }
                    UserMessage(R.string.install_success, entry.displayName)
                }
                is InstallResult.Failure -> {
                    Log.w(TAG, "Installation von ${entry.packageName} fehlgeschlagen: ${result.status} ${result.message}")
                    UserMessage(R.string.install_failed, entry.displayName)
                }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Prüfung für ${entry.packageName} fehlgeschlagen", e)
            UserMessage(R.string.install_verification_failed, entry.displayName)
        } catch (e: IOException) {
            Log.e(TAG, "Installation von ${entry.packageName} abgebrochen", e)
            UserMessage(R.string.install_failed, entry.displayName)
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Installationssitzung für ${entry.packageName} nicht nutzbar", e)
            UserMessage(R.string.install_failed, entry.displayName)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Installationsauftrag für ${entry.packageName} abgelehnt", e)
            UserMessage(R.string.install_failed, entry.displayName)
        }
        _uiState.update {
            it.copy(appStatuses = it.appStatuses - entry.packageName, message = message)
        }
        updateAppStatuses()
    }

    fun messageShown(id: Long) {
        _uiState.update { if (it.message?.id == id) it.copy(message = null) else it }
    }

    fun openApp(packageName: String) {
        val context = getApplication<Application>()
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (intent == null) {
            _uiState.update { it.copy(message = UserMessage(R.string.open_failed)) }
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun setStatus(packageName: String, status: AppStatus) {
        _uiState.update { it.copy(appStatuses = it.appStatuses + (packageName to status)) }
    }

    private companion object {
        const val TAG = "CatalogViewModel"
    }
}
