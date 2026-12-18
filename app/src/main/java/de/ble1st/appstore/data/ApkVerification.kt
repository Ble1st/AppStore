package de.ble1st.appstore.data

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.URISyntaxException

/** Download überschreitet die im Katalog angekündigte Größe (oder liefert weniger). */
class ApkSizeMismatchException(message: String) : IOException(message)

/**
 * Reine Prüflogik ohne Android-Abhängigkeit, damit sie sich in JVM-Unit-Tests abdecken lässt
 * (siehe `ApkVerificationTest`). [AppInstaller] ruft diese Funktionen auf den Session-Bytes auf.
 *
 * Grundsatz überall: **fail-closed**. Fehlt eine Angabe, die für die Prüfung nötig ist, wird die
 * Installation abgelehnt – früher wurde z. B. bei leerem `signerSha256` die Signaturprüfung
 * einfach übersprungen, womit allein der Datei-Hash aus demselben (noch unsignierten) Katalog
 * über die Identität der App entschied.
 */
object ApkVerification {
    /** Obergrenze für eine einzelne APK – schützt vor einem Katalogeintrag, der den Speicher füllt. */
    const val MAX_APK_BYTES: Long = 512L * 1024 * 1024

    private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")
    private val PACKAGE_NAME = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    fun isSha256Hex(value: String): Boolean = SHA256_HEX.matches(value)

    /**
     * Prüft einen Katalogeintrag, bevor irgendetwas heruntergeladen wird. Wirft
     * [SecurityException] bei jeder fehlenden oder unplausiblen Angabe.
     */
    fun requireInstallable(entry: CatalogEntry) {
        if (!PACKAGE_NAME.matches(entry.packageName)) {
            throw SecurityException("Ungültiger Paketname: ${entry.packageName}")
        }
        if (!isSha256Hex(entry.sha256)) {
            throw SecurityException("Katalogeintrag ${entry.packageName} ohne gültigen SHA-256 der APK")
        }
        if (!isSha256Hex(entry.signerSha256)) {
            throw SecurityException("Katalogeintrag ${entry.packageName} ohne gültigen Signierer-Fingerabdruck (signerSha256)")
        }
        if (entry.sizeBytes <= 0 || entry.sizeBytes > MAX_APK_BYTES) {
            throw SecurityException("Unplausible APK-Größe ${entry.sizeBytes} für ${entry.packageName}")
        }
        requireHttpsUrl(entry.downloadUrl)
    }

    /** Nur absolute https-URLs mit Host; alles andere (http, file, content, relativ) wird abgelehnt. */
    fun requireHttpsUrl(url: String): URI {
        val uri = try {
            URI(url)
        } catch (e: URISyntaxException) {
            throw SecurityException("Ungültige Download-Adresse: $url")
        }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
            throw SecurityException("Download-Adresse muss https:// verwenden: $url")
        }
        return uri
    }

    /** Vergleicht den berechneten Hash der Session-Bytes mit dem Katalogwert. */
    fun requireSha256Match(actualHex: String, expectedHex: String) {
        if (!isSha256Hex(expectedHex) || !actualHex.equals(expectedHex, ignoreCase = true)) {
            throw SecurityException("Prüfsumme stimmt nicht: erwartet $expectedHex, erhalten $actualHex")
        }
    }

    /**
     * Genau ein Signierer, und dessen Zertifikatshistorie muss [expectedSignerHex] enthalten
     * (Historie statt nur aktuellem Zertifikat, damit Schlüsselrotation funktioniert).
     * Leerer oder ungültiger Erwartungswert ⇒ Ablehnung, nie Überspringen.
     */
    fun requireSigner(hasMultipleSigners: Boolean, signerHistoryHex: List<String>, expectedSignerHex: String) {
        if (!isSha256Hex(expectedSignerHex)) {
            throw SecurityException("Kein gültiger erwarteter Signierer angegeben – Installation abgelehnt")
        }
        if (hasMultipleSigners) throw SecurityException("Mehrere Signierer werden nicht akzeptiert")
        if (signerHistoryHex.isEmpty()) throw SecurityException("APK enthält keine Signaturinformationen")
        if (signerHistoryHex.none { it.equals(expectedSignerHex, ignoreCase = true) }) {
            throw SecurityException("Erwarteter Signierer nicht in der Zertifikatshistorie der APK")
        }
    }

    /**
     * Paketname, Mindestversion und Downgrade-Schutz. [installedVersionCode] ist null, wenn das
     * Paket nicht installiert (oder für diese App nicht sichtbar) ist – Downgrades verhindert das
     * System dann zusätzlich selbst, da wir nie INSTALL_ALLOW_DOWNGRADE setzen.
     *
     * `entry.versionCode == 0` heißt „unbekannt“: Das kommt vor, wenn der Eintrag aus einem
     * GitHub-Release stammt und dessen Notizen keinen Versionscode nennen. Dann entscheidet die
     * APK selbst über ihre Version; Pflicht bleiben Paketname, Mindestversion und der
     * Downgrade-Schutz gegen die installierte Version.
     */
    fun requirePackageAndVersion(
        apkPackageName: String,
        apkVersionCode: Long,
        entry: CatalogEntry,
        installedVersionCode: Long?,
    ) {
        if (apkPackageName != entry.packageName) {
            throw SecurityException("Paketname der APK ($apkPackageName) passt nicht zum Katalog (${entry.packageName})")
        }
        if (apkVersionCode < entry.minVersionCode) {
            throw SecurityException("Versionscode $apkVersionCode < Mindestversion ${entry.minVersionCode}")
        }
        if (entry.versionCode > 0 && apkVersionCode != entry.versionCode) {
            throw SecurityException("Versionscode $apkVersionCode weicht vom Katalog (${entry.versionCode}) ab")
        }
        if (installedVersionCode != null && apkVersionCode < installedVersionCode) {
            throw SecurityException("Downgrade von $installedVersionCode auf $apkVersionCode nicht erlaubt")
        }
    }

    /**
     * Kopiert höchstens [expectedBytes] Bytes und verlangt genau diese Menge – ein Server, der mehr
     * (oder weniger) liefert als angekündigt, bricht den Vorgang ab, statt die Session zu füllen.
     */
    fun copyExactly(input: InputStream, output: OutputStream, expectedBytes: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > expectedBytes) {
                throw ApkSizeMismatchException("Download größer als angekündigt ($expectedBytes Bytes)")
            }
            output.write(buffer, 0, read)
        }
        if (total != expectedBytes) {
            throw ApkSizeMismatchException("Download unvollständig: $total von $expectedBytes Bytes")
        }
        return total
    }

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
