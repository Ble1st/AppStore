package de.ble1st.appstore.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Ergebnis eines Release-Abrufs: gefundene Einträge plus die Ziele, die nichts lieferten. */
data class ReleaseSnapshot(
    val entries: List<CatalogEntry>,
    val skipped: Map<String, String>,
)

/**
 * Holt für jedes Installationsziel das neueste GitHub-Release und macht daraus Katalogeinträge
 * ([GitHubReleases.parse]). Damit braucht der Store keinen eigenen Katalog-Server: Er fragt die
 * Repos selbst, zeigt die Releases an und installiert bzw. aktualisiert daraus.
 *
 * Die Prüfungen bleiben dieselben wie beim Server-Katalog: SHA-256 und Größe stammen aus dem
 * Asset-Digest der API, der erwartete Signierer aus der Policy, und [AppInstaller] prüft vor dem
 * `commit()` die tatsächlichen Bytes (Hash, Signatur, Paketname, keine Downgrades).
 */
class ReleaseCatalogSource(
    private val appStoreSignerSha256: String?,
    private val targets: List<InstallTarget> = InstallTargets.all,
    private val fetch: (String) -> ByteArray = { HttpsFetcher.fetch(it, GitHubReleases.MAX_API_BYTES) },
) {
    suspend fun load(): Result<ReleaseSnapshot> = withContext(Dispatchers.IO) {
        val entries = mutableListOf<CatalogEntry>()
        val skipped = linkedMapOf<String, String>()
        var unerreichbar = 0

        for (target in targets) {
            val signer = InstallTargetPolicy.expectedSigner(target, appStoreSignerSha256)
            val json = try {
                String(fetch(GitHubReleases.apiUrl(target.repository)), Charsets.UTF_8)
            } catch (e: CatalogException) {
                // Noch kein Release (HTTP 404) ist der Normalfall, ein Netzfehler nicht.
                skipped[target.packageName] = e.message ?: e.javaClass.simpleName
                unerreichbar++
                continue
            }
            val lookup = GitHubReleases.parse(target, signer, json)
            val entry = lookup.entry
            if (entry == null) {
                skipped[target.packageName] = lookup.reason
                Log.i(TAG, "Kein Eintrag für ${target.id}: ${lookup.reason}")
            } else {
                entries += entry
            }
        }

        if (entries.isEmpty() && unerreichbar == targets.size) {
            return@withContext Result.failure(
                CatalogTransportException("Kein Ziel erreichbar (GitHub nicht abfragbar)")
            )
        }
        Log.i(TAG, "Releases gelesen: ${entries.size} Einträge, ${skipped.size} übersprungen")
        Result.success(ReleaseSnapshot(entries, skipped))
    }

    private companion object {
        const val TAG = "ReleaseCatalogSource"
    }
}
