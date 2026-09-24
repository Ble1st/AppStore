package de.ble1st.appstore.data

import com.google.crypto.tink.subtle.Ed25519Verify
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.util.Base64

/** Oberklasse aller Gründe, aus denen ein Katalog nicht angenommen wird – die UI unterscheidet sie. */
sealed class CatalogException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Im Build ist kein (gültiger) öffentlicher Katalog-Schlüssel hinterlegt – fail-closed. */
class CatalogKeyMissingException : CatalogException("Kein Katalog-Schlüssel eingebaut (APPSTORE_CATALOG_PUBKEY)")

/** Signatur fehlt, ist unlesbar oder passt nicht zu den Katalog-Bytes. */
class CatalogSignatureException(message: String) : CatalogException(message)

/** Katalog ist älter als der zuletzt akzeptierte bzw. der eingebaute Mindestwert (Replay). */
class CatalogReplayException(val timestamp: Long, val required: Long) :
    CatalogException("Katalog-Zeitstempel $timestamp liegt vor dem Mindestwert $required")

/** Signatur gültig, aber Inhalt verletzt das Katalog-Format (siehe [CatalogVerification]). */
class CatalogFormatException(message: String) : CatalogException(message)

/** Netzwerk-/Transportfehler beim Abruf (kein https, HTTP-Fehler, zu groß, Timeout …). */
class CatalogTransportException(message: String, cause: Throwable? = null) : CatalogException(message, cause)

/** Ein geprüfter, angenommener Katalog. [timestamp] in Unix-Sekunden, wie signiert. */
data class SignedCatalog(
    val timestamp: Long,
    val entries: List<CatalogEntry>,
)

/**
 * Reine Prüflogik für den Server-Katalog ohne Android-Abhängigkeit (JVM-Unit-Tests, siehe
 * `CatalogVerificationTest`). Reihenfolge ist Absicht und entspricht Accrescent
 * (`RepoDataVerifier`/`RepoDataRepository.fetchRepoData`):
 *
 * 1. **Signatur zuerst** – Ed25519 über die exakten Bytes von `catalog.json`. Erst danach wird
 *    überhaupt geparst; ein Angreifer ohne Schlüssel erreicht den JSON-Parser nie.
 * 2. **Format** strikt prüfen (siehe unten) – auch ein signierter Katalog mit Tippfehler wird
 *    abgelehnt statt halb übernommen.
 * 3. **Replay-Schutz** – der signierte Zeitstempel darf nicht kleiner sein als
 *    max(zuletzt akzeptierter Wert, eingebauter Mindestwert). Gleich ist erlaubt: derselbe Katalog
 *    darf erneut geladen werden.
 *
 * ## Format `catalog.json` (formatVersion 1)
 * ```json
 * {
 *   "formatVersion": 1,
 *   "timestamp": 1790208000,
 *   "apps": [
 *     {
 *       "id": "galerie",
 *       "displayName": "Galerie",
 *       "packageName": "de.ble1st.galerie",
 *       "versionName": "1.2",
 *       "versionCode": 12,
 *       "minVersionCode": 10,
 *       "sizeBytes": 8400000,
 *       "sha256": "<64 Hex-Zeichen, SHA-256 der APK>",
 *       "signerSha256": "<64 Hex-Zeichen, SHA-256 des Signaturzertifikats>",
 *       "downloadUrl": "https://server/galerie-12.apk",
 *       "changelog": "## 1.2\n- …"
 *     }
 *   ]
 * }
 * ```
 * `changelog` und `minVersionCode` sind optional (Standard "" bzw. 0), alles andere Pflicht.
 * Zahlen müssen echte Ganzzahlen sein (keine Strings, keine Kommazahlen). Unbekannte Felder werden
 * ignoriert, eine unbekannte `formatVersion` dagegen abgelehnt.
 *
 * ## Signatur `catalog.json.sig`
 * Base64 (Standard-Alphabet) der 64 Byte langen Ed25519-Signatur über die Datei-Bytes von
 * `catalog.json`; Leerraum/Zeilenumbrüche drumherum werden ignoriert. Erzeugt von
 * `tools/catalog_tool.py sign`.
 */
object CatalogVerification {
    const val FORMAT_VERSION = 1
    const val MAX_CATALOG_BYTES = 2 * 1024 * 1024
    const val MAX_SIGNATURE_BYTES = 1024
    const val MAX_APPS = 500

    private const val PUBLIC_KEY_BYTES = 32
    private const val SIGNATURE_BYTES = 64
    private const val MAX_SHORT_TEXT = 200
    private const val MAX_CHANGELOG = 20_000
    private val ID = Regex("^[A-Za-z0-9._-]{1,100}$")
    private val HEX_KEY = Regex("^[0-9a-fA-F]{64}$")

    /**
     * Wandelt den eingebauten Schlüsseltext (Hex oder Base64) in 32 Rohbytes. `null` bei leerem
     * oder ungültigem Wert – der Aufrufer behandelt das als [CatalogKeyMissingException].
     */
    fun decodePublicKey(text: String): ByteArray? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val bytes = if (HEX_KEY.matches(trimmed)) {
            trimmed.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        } else {
            runCatching { Base64.getDecoder().decode(trimmed) }.getOrNull()
        }
        return bytes?.takeIf { it.size == PUBLIC_KEY_BYTES }
    }

    /** Liest `catalog.json.sig` (Base64-Text) in 64 Rohbytes. */
    fun decodeSignature(sigFile: ByteArray): ByteArray {
        if (sigFile.size > MAX_SIGNATURE_BYTES) throw CatalogSignatureException("Signaturdatei zu groß")
        val text = String(sigFile, Charsets.US_ASCII).filterNot { it.isWhitespace() }
        val bytes = try {
            Base64.getDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            throw CatalogSignatureException("Signaturdatei ist kein gültiges Base64")
        }
        if (bytes.size != SIGNATURE_BYTES) {
            throw CatalogSignatureException("Signatur hat ${bytes.size} statt $SIGNATURE_BYTES Bytes")
        }
        return bytes
    }

    /** Ed25519 über die exakten Katalog-Bytes; wirft bei jeder Abweichung. */
    fun requireValidSignature(publicKey: ByteArray, catalogBytes: ByteArray, sigFile: ByteArray) {
        if (publicKey.size != PUBLIC_KEY_BYTES) throw CatalogKeyMissingException()
        val signature = decodeSignature(sigFile)
        try {
            Ed25519Verify(publicKey).verify(signature, catalogBytes)
        } catch (e: GeneralSecurityException) {
            throw CatalogSignatureException("Katalog-Signatur ungültig")
        }
    }

    /** Wirft [CatalogReplayException], wenn [timestamp] < max([lastAccepted], [minTimestamp]). */
    fun requireFresh(timestamp: Long, lastAccepted: Long?, minTimestamp: Long) {
        val required = maxOf(lastAccepted ?: 0L, minTimestamp)
        if (timestamp < required) throw CatalogReplayException(timestamp, required)
    }

    /**
     * Kompletter Prüfweg: Signatur → Parsen → Replay. [publicKey] `null` ⇒ fail-closed.
     */
    fun verifyAndParse(
        publicKey: ByteArray?,
        catalogBytes: ByteArray,
        sigFile: ByteArray,
        lastAccepted: Long?,
        minTimestamp: Long,
    ): SignedCatalog {
        if (publicKey == null) throw CatalogKeyMissingException()
        if (catalogBytes.size > MAX_CATALOG_BYTES) throw CatalogFormatException("Katalog zu groß")
        requireValidSignature(publicKey, catalogBytes, sigFile)
        val catalog = parse(catalogBytes)
        requireFresh(catalog.timestamp, lastAccepted, minTimestamp)
        return catalog
    }

    /** Strikter Parser; nur nach erfolgreicher Signaturprüfung aufrufen. */
    fun parse(catalogBytes: ByteArray): SignedCatalog {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(catalogBytes))
                .toString()
        } catch (e: CharacterCodingException) {
            throw CatalogFormatException("Katalog ist kein gültiges UTF-8")
        }
        val root = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw CatalogFormatException("Katalog ist kein JSON-Objekt: ${e.message}")
        }

        val formatVersion = root.requireLong("formatVersion", "Katalog")
        if (formatVersion != FORMAT_VERSION.toLong()) {
            throw CatalogFormatException("Unbekannte formatVersion $formatVersion")
        }
        val timestamp = root.requireLong("timestamp", "Katalog")
        if (timestamp <= 0) throw CatalogFormatException("timestamp muss positiv sein")

        val apps = root.opt("apps") as? JSONArray
            ?: throw CatalogFormatException("Feld \"apps\" fehlt oder ist keine Liste")
        if (apps.length() > MAX_APPS) throw CatalogFormatException("Zu viele Einträge (${apps.length()})")

        val entries = ArrayList<CatalogEntry>(apps.length())
        val ids = HashSet<String>()
        val packages = HashSet<String>()
        for (i in 0 until apps.length()) {
            val obj = apps.opt(i) as? JSONObject
                ?: throw CatalogFormatException("Eintrag $i ist kein Objekt")
            val entry = parseEntry(obj, "Eintrag $i")
            if (!ids.add(entry.id)) throw CatalogFormatException("Doppelte id \"${entry.id}\"")
            if (!packages.add(entry.packageName)) {
                throw CatalogFormatException("Doppelter packageName \"${entry.packageName}\"")
            }
            entries += entry
        }
        return SignedCatalog(timestamp, entries)
    }

    private fun parseEntry(obj: JSONObject, where: String): CatalogEntry {
        val id = obj.requireString("id", where, MAX_SHORT_TEXT)
        if (!ID.matches(id)) throw CatalogFormatException("$where: ungültige id \"$id\"")
        val versionCode = obj.requireLong("versionCode", where)
        val minVersionCode = obj.optionalLong("minVersionCode", where) ?: 0L
        val entry = CatalogEntry(
            id = id,
            displayName = obj.requireString("displayName", where, MAX_SHORT_TEXT),
            packageName = obj.requireString("packageName", where, MAX_SHORT_TEXT),
            versionName = obj.requireString("versionName", where, MAX_SHORT_TEXT),
            versionCode = versionCode,
            sizeBytes = obj.requireLong("sizeBytes", where),
            sha256 = obj.requireString("sha256", where, 64),
            downloadUrl = obj.requireString("downloadUrl", where, 2048),
            changelog = obj.optionalString("changelog", where, MAX_CHANGELOG).orEmpty(),
            signerSha256 = obj.requireString("signerSha256", where, 64),
            minVersionCode = minVersionCode,
        )
        if (versionCode <= 0) throw CatalogFormatException("$where: versionCode muss positiv sein")
        if (minVersionCode < 0 || minVersionCode > versionCode) {
            throw CatalogFormatException("$where: minVersionCode muss zwischen 0 und versionCode liegen")
        }
        // Dieselben Regeln wie vor jeder Installation (Paketname, Hashes, Größe, https) – schon
        // beim Laden, damit ein fehlerhafter Eintrag gar nicht erst in der Liste erscheint.
        try {
            ApkVerification.requireInstallable(entry)
        } catch (e: SecurityException) {
            throw CatalogFormatException("$where: ${e.message}")
        }
        return entry
    }

    private fun JSONObject.requireString(key: String, where: String, maxLength: Int): String =
        optionalString(key, where, maxLength)
            ?: throw CatalogFormatException("$where: Pflichtfeld \"$key\" fehlt")

    private fun JSONObject.optionalString(key: String, where: String, maxLength: Int): String? {
        if (!has(key)) return null
        val value = opt(key) as? String
            ?: throw CatalogFormatException("$where: \"$key\" muss ein Text sein")
        if (value.isBlank() && key != "changelog") throw CatalogFormatException("$where: \"$key\" ist leer")
        if (value.length > maxLength) throw CatalogFormatException("$where: \"$key\" ist zu lang")
        return value
    }

    private fun JSONObject.requireLong(key: String, where: String): Long =
        optionalLong(key, where) ?: throw CatalogFormatException("$where: Pflichtfeld \"$key\" fehlt")

    /** Nur echte Ganzzahlen – org.json würde "12" oder 12.5 sonst stillschweigend umwandeln. */
    private fun JSONObject.optionalLong(key: String, where: String): Long? {
        if (!has(key)) return null
        val value: Any = opt(key) ?: JSONObject.NULL
        val number: Long? = if (value is Int) {
            value.toLong()
        } else if (value is Long) {
            value
        } else if (value is java.math.BigInteger && value.bitLength() < 64) {
            value.toLong()
        } else {
            null
        }
        return number ?: throw CatalogFormatException("$where: \"$key\" muss eine Ganzzahl sein")
    }
}
