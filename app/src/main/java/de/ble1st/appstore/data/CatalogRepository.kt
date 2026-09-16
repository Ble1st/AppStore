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
)

/**
 * KONZEPT – noch nicht implementiert (auf ausdrücklichen Wunsch: erst das Grundgerüst, der
 * eigentliche Bezugsmechanismus folgt später). Diese Klasse hält absichtlich nur die geplante
 * Architektur als Dokumentation fest, damit eine spätere Umsetzung nicht bei null anfängt:
 *
 * 1. Server liefert unter `<serverUrl>/catalog.json` eine signierte Manifest-Liste aller
 *    verfügbaren Apps (Felder wie in [CatalogEntry]). Signatur wird vor dem Parsen geprüft
 *    (z. B. Ed25519 über ein im Client fest hinterlegtes Public-Key), damit ein kompromittierter
 *    Server keine beliebigen APKs unterschieben kann.
 * 2. Der Katalog wird lokal zwischengespeichert (DataStore oder Room), damit die Liste auch ohne
 *    Netz sichtbar bleibt; ein manueller "Aktualisieren"-Button und ein periodischer
 *    WorkManager-Job (ähnlich `UploadWorker` im Galerie-Projekt) halten ihn aktuell.
 * 3. Ein Download läuft über WorkManager in den App-eigenen Cache-Ordner, NICHT direkt in den
 *    öffentlichen Speicher – das APK ist bis zur erfolgreichen Prüfung nicht vertrauenswürdig.
 * 4. Nach dem Download wird der SHA-256-Hash der Datei gegen [CatalogEntry.sha256] geprüft,
 *    bevor überhaupt eine Installation angestoßen wird. Ein Hash-Mismatch verwirft die Datei
 *    sofort, ohne den Nutzer zu fragen.
 * 5. Die Installation selbst läuft über die `PackageInstaller`-Session-API (KEIN
 *    `Intent.ACTION_VIEW` auf eine `file://`-URI, das ist seit Android N wegen `FileProvider`-
 *    Restriktionen ohnehin nicht mehr erlaubt) – das zeigt dem Nutzer den normalen
 *    System-Installationsdialog, sofern der Store nicht als Device-Owner/Profile-Owner läuft.
 *    Warden ist bereits Device-Owner auf dem Testgerät; eine spätere Option wäre, App Store und
 *    Warden so zu verzahnen, dass Installationen aus dem eigenen Katalog per
 *    `DevicePolicyManager`/`PackageInstaller.SessionParams` still (ohne Nutzerbestätigung)
 *    laufen – das ist aber eine bewusste spätere Design-Entscheidung, kein Teil dieses Konzepts.
 * 6. Zertifikatsprüfung der HTTPS-Verbindung läuft über den normalen System-Vertrauensspeicher,
 *    kein eigener, alles akzeptierender TrustManager.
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
