package de.ble1st.appstore.data

/**
 * Ein einzelner Eintrag im App-Katalog, wie ihn der Server später liefern soll.
 * Felder bereits jetzt festgelegt, damit UI (Katalog-Bildschirm) und Speicherformat sich nicht
 * mehr ändern müssen, sobald der eigentliche Abruf implementiert wird.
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

/**
 * KONZEPT – noch nicht implementiert (auf ausdrücklichen Wunsch: erst das Grundgerüst, der
 * eigentliche Bezugsmechanismus folgt später). Diese Klasse hält absichtlich nur die geplante
 * Architektur als Dokumentation fest, damit eine spätere Umsetzung nicht bei null anfängt:
 *
 * 1. Server liefert unter `<serverUrl>/catalog.json` eine signierte Manifest-Liste aller
 *    verfügbaren Apps. Signatur wird vor dem Parsen geprüft (Ed25519 über einen im Client fest
 *    hinterlegten Public Key), damit ein kompromittierter Server keine beliebigen APKs
 *    unterschieben kann.
 * 2. Schutz gegen alte Kataloge (Replay): Der signierte Katalog enthält einen monoton steigenden
 *    Zeitstempel. Der zuletzt akzeptierte Wert wird persistiert (DataStore); ein Katalog mit
 *    kleinerem Wert wird abgewiesen, auch wenn seine Signatur gültig ist – sonst könnte ein
 *    Angreifer einen alten Katalog mit einer bekannt verwundbaren App-Version erneut ausliefern.
 *    Zusätzlich ein im Client fest eingebauter Mindestwert, damit auch eine frische Installation
 *    keinen uralten Katalog akzeptiert.
 * 3. [CatalogEntry] wird dafür um zwei Felder erweitert: `signerSha256` (SHA-256 des
 *    Signaturzertifikats der App, Hex) und `minVersionCode`. Der Datei-Hash allein reicht nicht:
 *    Er beweist nur, dass die Datei zum Katalog passt, nicht, wer die App signiert hat.
 * 4. Der Katalog wird lokal zwischengespeichert (DataStore oder Room), damit die Liste auch ohne
 *    Netz sichtbar bleibt; ein manueller "Aktualisieren"-Button und ein periodischer
 *    WorkManager-Job (ähnlich `UploadWorker` im Galerie-Projekt) halten ihn aktuell.
 * 5. Installation über die `PackageInstaller`-Session-API (KEIN `Intent.ACTION_VIEW` auf eine
 *    `file://`-URI). Der Download wird direkt in die Session gestreamt statt in eine Cache-Datei;
 *    geprüft wird danach auf den Session-Bytes (`Session.openRead`), also genau auf dem, was
 *    installiert wird – eine separat geprüfte Cache-Datei ließe ein Zeitfenster zum Austausch.
 *    Vor `commit()` MUSS gelten, sonst `abandon()`:
 *    - SHA-256 der Session-Bytes == [CatalogEntry.sha256].
 *    - Genau EIN Signierer, und `signerSha256` steht in `signingCertificateHistory` (Historie
 *      statt nur aktuellem Zertifikat, damit Schlüsselrotation funktioniert).
 *      `getPackageArchiveInfo` mit `GET_SIGNING_CERTIFICATES or GET_SIGNATURES` aufrufen – nur
 *      mit dem neuen Flag bricht die Prüfung auf der Erstauslieferung von Android 13.
 *    - `versionCode >= minVersionCode` und bei Updates >= installierte Version (Downgrade-Schutz).
 * 6. SessionParams: `setAppPackageName(packageName)` (die Session kann dann kein anderes Paket
 *    installieren), `setSize`, ab Android 13 `setPackageSource(PACKAGE_SOURCE_STORE)`.
 *    `REQUEST_INSTALL_PACKAGES` kommt erst mit dieser Umsetzung ins Manifest.
 * 7. Optional später, nicht Teil der ersten Version: Updates ohne Nachfrage
 *    (`setRequireUserAction(USER_ACTION_NOT_REQUIRED)`, Permission
 *    `UPDATE_PACKAGES_WITHOUT_USER_ACTION`) und `setRequestUpdateOwnership(true)` ab Android 14
 *    (Permission `ENFORCE_UPDATE_OWNERSHIP`). Stille Updates greifen nur, wenn die Ziel-App ein
 *    von der Android-Version abhängiges Mindest-targetSdk erfüllt – dafür eine Tabelle pflegen,
 *    sonst fällt es stillschweigend auf den normalen Dialog zurück. Eine Verzahnung mit Warden
 *    (Device Owner) für stille Erstinstallationen bleibt eine eigene, spätere Design-Entscheidung.
 * 8. Zertifikatsprüfung der HTTPS-Verbindung läuft über den normalen System-Vertrauensspeicher,
 *    kein eigener, alles akzeptierender TrustManager.
 *
 * Bewusst NICHT vorgesehen (Weniger-Funktionen-Prinzip; eigene Apps, ein Server, Universal-APKs):
 * Split-APKs, fortsetzbare Downloads, Spiegelserver, mehrere Repositories.
 *
 * Vorbild: Accrescent (Apache 2.0, lokal unter `referenz/Accrescent`), ebenfalls ein Server mit
 * fest eingebautem Ed25519-Schlüssel; Pfade relativ zu `app/src/main/java/app/accrescent/client/`:
 * - Zeitstempel/Replay-Schutz: `data/RepoDataRepository.kt` (`fetchRepoData`)
 * - Signaturprüfung des Katalogs: `util/RepoDataVerifier.kt`
 * - Signierer und Mindestversion auf den Session-Bytes: `data/appmanager/AppManager.kt`
 *   (`verifyPackageInfo`), SessionParams ebd. (`createSessionParams`)
 * F-Droid (`referenz/F-Droid-Client`, GPLv3 – nur als Muster, keinen Code übernehmen):
 * targetSdk-Tabelle für stille Updates in `app/src/main/kotlin/org/fdroid/install/SessionInstallManager.kt`.
 *
 * Aktuell gibt [getCatalog] immer eine leere Liste zurück – es findet keinerlei Netzwerkzugriff
 * statt, unabhängig davon, was in [AppStoreSettings.serverUrl] gespeichert ist.
 */
class CatalogRepository {
    suspend fun getCatalog(serverUrl: String): Result<List<CatalogEntry>> {
        if (serverUrl.isBlank()) return Result.success(emptyList())
        // Konzept, siehe Klassen-KDoc – hier folgt später der eigentliche Netzwerkabruf.
        return Result.success(emptyList())
    }
}
