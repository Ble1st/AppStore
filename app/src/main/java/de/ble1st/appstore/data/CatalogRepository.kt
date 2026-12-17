package de.ble1st.appstore.data

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import de.ble1st.appstore.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Ein einzelner Eintrag im App-Katalog, wie ihn der Server liefert (Format siehe
 * [CatalogVerification]).
 */
data class CatalogEntry(
    val id: String,
    val displayName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val sizeBytes: Long,
    val sha256: String,
    val downloadUrl: String,
    val changelog: String = "",
    val signerSha256: String = "",
    val minVersionCode: Long = 0,
)

/** Ergebnis für die UI: Einträge plus Zeitstempel des signierten Katalogs und Herkunft. */
data class CatalogSnapshot(
    val entries: List<CatalogEntry>,
    val timestamp: Long,
    val fromCache: Boolean,
)

private val Context.catalogDataStore by preferencesDataStore(name = "appstore_catalog")

/**
 * Bezug des signierten App-Katalogs. Umgesetzt nach dem ursprünglichen Konzept (Vorbild Accrescent,
 * lokal unter `referenz/Accrescent`: `data/RepoDataRepository.kt` `fetchRepoData`,
 * `util/RepoDataVerifier.kt`):
 *
 * 1. `<serverUrl>/catalog.json` und `<serverUrl>/catalog.json.sig` per HTTPS laden
 *    ([HttpsFetcher]: nur https, auch bei Weiterleitungen, Timeouts, Größenlimit).
 * 2. Ed25519-Signatur über die exakten Bytes prüfen, **bevor** geparst wird. Der öffentliche
 *    Schlüssel ist fest in den Build eingebaut ([BuildConfig.CATALOG_PUBKEY], siehe
 *    `tools/README.md`); fehlt er, bleibt der Katalog leer (fail-closed) – ein kompromittierter
 *    Server kann so keine APKs unterschieben.
 * 3. Replay-Schutz: Der signierte Zeitstempel muss ≥ max(zuletzt akzeptierter Wert aus DataStore,
 *    [BuildConfig.CATALOG_MIN_TIMESTAMP]) sein – ein alter, gültig signierter Katalog mit bekannt
 *    verwundbarer App-Version wird abgewiesen, auch bei einer frischen Installation.
 * 4. Der zuletzt angenommene Katalog wird roh (Bytes + Signatur) in `filesDir/catalog/`
 *    zwischengespeichert und beim Laden erneut vollständig geprüft – die Liste bleibt offline
 *    sichtbar, und eine manipulierte Cache-Datei wird verworfen statt angezeigt.
 *
 * Bewusst KEIN periodischer WorkManager-Abruf: Diese Version installiert nichts im Hintergrund,
 * der Katalog wird beim Öffnen der App und über „Aktualisieren“ geladen. Ein Hintergrundjob brächte
 * eine weitere Abhängigkeit und Netzverkehr ohne sichtbaren Nutzen; sinnvoll erst zusammen mit
 * stillen Updates (siehe Punkt 7 unten).
 *
 * Offen / später (Punkt 7 des Konzepts): stille Updates und Update-Ownership sind im
 * [AppInstaller] vorbereitet; eine Verzahnung mit Warden (Device Owner) für stille
 * Erstinstallationen bleibt eine eigene Entscheidung. Bewusst NICHT vorgesehen: Split-APKs,
 * fortsetzbare Downloads, Spiegelserver, mehrere Repositories.
 */
class CatalogRepository(
    private val context: Context,
    private val publicKey: ByteArray? = CatalogVerification.decodePublicKey(BuildConfig.CATALOG_PUBKEY),
    private val minTimestamp: Long = BuildConfig.CATALOG_MIN_TIMESTAMP,
) {
    private object Keys {
        val LAST_TIMESTAMP = longPreferencesKey("last_accepted_timestamp")
        val CACHE_SERVER = stringPreferencesKey("cache_server_url")
    }

    /** Abruf und Cache-Zugriff nie gleichzeitig – sonst könnte ein alter Stand den neuen überschreiben. */
    private val mutex = Mutex()
    private val cacheDir get() = File(context.filesDir, "catalog")
    private val cacheCatalog get() = File(cacheDir, "catalog.json")
    private val cacheSignature get() = File(cacheDir, "catalog.json.sig")

    val hasPublicKey: Boolean get() = publicKey != null

    /**
     * Zuletzt angenommener Katalog für [serverUrl] aus dem Zwischenspeicher, erneut geprüft.
     * `null`, wenn keiner vorliegt, er zu einem anderen Server gehört oder die Prüfung scheitert.
     */
    suspend fun loadCached(serverUrl: String): CatalogSnapshot? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val key = publicKey ?: return@withLock null
            val prefs = context.catalogDataStore.data.first()
            if (serverUrl.isBlank() || prefs[Keys.CACHE_SERVER] != normalize(serverUrl)) return@withLock null
            if (!cacheCatalog.isFile || !cacheSignature.isFile) return@withLock null
            try {
                val catalog = CatalogVerification.verifyAndParse(
                    publicKey = key,
                    catalogBytes = cacheCatalog.readBytes(),
                    sigFile = cacheSignature.readBytes(),
                    lastAccepted = prefs[Keys.LAST_TIMESTAMP],
                    minTimestamp = minTimestamp,
                )
                Log.i(TAG, "Zwischengespeicherter Katalog geladen: ${catalog.entries.size} Einträge, Stand ${catalog.timestamp}")
                CatalogSnapshot(catalog.entries, catalog.timestamp, fromCache = true)
            } catch (e: IOException) {
                Log.w(TAG, "Zwischengespeicherter Katalog verworfen", e)
                clearCacheFiles()
                null
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Zwischengespeicherter Katalog ist unlesbar", e)
                clearCacheFiles()
                null
            }
        }
    }

    /**
     * Lädt, prüft und übernimmt den Katalog von [serverUrl]. Leere Adresse ⇒ leerer Katalog.
     * Fehler kommen als [CatalogException]-Unterklasse im [Result] zurück.
     */
    suspend fun refresh(serverUrl: String): Result<CatalogSnapshot> = withContext(Dispatchers.IO) {
        if (serverUrl.isBlank()) return@withContext Result.success(CatalogSnapshot(emptyList(), 0, fromCache = false))
        val key = publicKey ?: return@withContext Result.failure(CatalogKeyMissingException())
        mutex.withLock {
            try {
                val base = normalize(serverUrl)
                Log.i(TAG, "Katalog-Abruf von $base")
                val catalogBytes = HttpsFetcher.fetch("$base/catalog.json", CatalogVerification.MAX_CATALOG_BYTES)
                val sigBytes = HttpsFetcher.fetch("$base/catalog.json.sig", CatalogVerification.MAX_SIGNATURE_BYTES)
                val prefs = context.catalogDataStore.data.first()
                val lastAccepted = prefs[Keys.LAST_TIMESTAMP]
                val catalog = CatalogVerification.verifyAndParse(key, catalogBytes, sigBytes, lastAccepted, minTimestamp)

                // Erst Cache-Dateien, dann Zeitstempel: bricht der Prozess dazwischen ab, ist der
                // Zeitstempel höchstens zu alt (harmlos), nie neuer als der gespeicherte Katalog.
                writeAtomically(cacheCatalog, catalogBytes)
                writeAtomically(cacheSignature, sigBytes)
                context.catalogDataStore.edit {
                    it[Keys.LAST_TIMESTAMP] = maxOf(catalog.timestamp, lastAccepted ?: 0L)
                    it[Keys.CACHE_SERVER] = base
                }
                Log.i(TAG, "Katalog angenommen: ${catalog.entries.size} Einträge, Stand ${catalog.timestamp} (vorher $lastAccepted)")
                Result.success(CatalogSnapshot(catalog.entries, catalog.timestamp, fromCache = false))
            } catch (e: CatalogException) {
                Log.w(TAG, "Katalog abgelehnt/nicht geladen: ${e.javaClass.simpleName}: ${e.message}")
                Result.failure(e)
            } catch (e: Exception) {
                Log.e(TAG, "Katalog-Abruf unerwartet fehlgeschlagen", e)
                Result.failure(CatalogTransportException(e.message ?: e.javaClass.simpleName, e))
            }
        }
    }

    private fun normalize(serverUrl: String): String = serverUrl.trim().trimEnd('/')

    private fun writeAtomically(target: File, bytes: ByteArray) {
        cacheDir.mkdirs()
        val temp = File(cacheDir, "${target.name}.tmp")
        temp.outputStream().use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!temp.renameTo(target)) {
            temp.delete()
            throw CatalogTransportException("Zwischenspeicher ${target.name} nicht schreibbar")
        }
    }

    private fun clearCacheFiles() {
        cacheCatalog.delete()
        cacheSignature.delete()
    }

    private companion object {
        const val TAG = "CatalogRepository"
    }
}
