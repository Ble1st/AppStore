package de.ble1st.appstore.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Ergebnis einer Release-Abfrage: entweder ein Eintrag oder der Grund, warum es keinen gibt. */
data class ReleaseLookup(val entry: CatalogEntry?, val reason: String = "") {
    val ok: Boolean get() = entry != null
}

/**
 * Baut aus der Antwort von `GET /repos/<owner>/<repo>/releases/latest` einen Katalogeintrag – die
 * App fragt die Repos damit selbst nach Releases, ohne eigenen Katalog-Server.
 *
 * Reine Parselogik ohne Android-Abhängigkeit (JVM-Unit-Tests, siehe `GitHubReleasesTest`).
 *
 * Was hier **nicht** geglaubt, sondern geprüft wird (fail-closed):
 * - `sha256` und `sizeBytes` kommen aus dem `digest` des Assets bzw. dessen Größe; fehlt der
 *   Digest, gibt es keinen Eintrag – dann ließe sich der Download nicht gegen etwas festlegen.
 * - `signerSha256` stammt **nicht** aus der Antwort, sondern aus der Policy
 *   ([InstallTargetPolicy]): erwartet wird das Zertifikat dieses Stores bzw. Vigils Pin. Der
 *   Installer prüft danach, ob die APK wirklich so signiert ist.
 * - `downloadUrl` muss https sein, und es muss genau ein `.apk`-Asset geben. Trägt ein Release
 *   noch das alte `app-release.apk` **neben** dem neuen `<app>-<version>.apk`, entscheidet der
 *   Namensanfang der App ([InstallTarget.id]) – sonst gäbe es keinen eindeutigen Download.
 * - Entwürfe (`draft`) und Vorabversionen (`prerelease`) werden abgelehnt: Entwürfe sind nicht
 *   abrufbar und Vorabversionen nicht für alle gedacht.
 */
object GitHubReleases {
    const val MAX_API_BYTES = 512 * 1024
    private const val MAX_CHANGELOG = 20_000
    private val VERSION_CODE = Regex("""\(versionCode (\d+)\)""")
    private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")

    fun apiUrl(repository: String): String = "https://api.github.com/repos/$repository/releases/latest"

    /** Tag `v0.1` ⇒ Version `0.1`; andere Tags bleiben, wie sie sind. */
    fun versionFromTag(tag: String): String = tag.trim().removePrefix("v")

    /**
     * [appStoreSignerSha256] ist der Fingerabdruck dieses Stores; den erwarteten Signierer des
     * Ziels leitet [InstallTargetPolicy] daraus ab (Vigil behält seinen Pin). Fehlt er, wird
     * abgelehnt: ohne Erwartung ließe sich die Signatur der APK nicht prüfen.
     */
    fun parse(target: InstallTarget, appStoreSignerSha256: String?, json: String): ReleaseLookup {
        val signer = InstallTargetPolicy.expectedSigner(target, appStoreSignerSha256)
            ?: return ReleaseLookup(null, "kein erwarteter Signierer (Store-Zertifikat unbekannt)")
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            return ReleaseLookup(null, "Antwort ist kein JSON-Objekt: ${e.message}")
        }
        if (root.optBoolean("draft", false)) return ReleaseLookup(null, "Release ist ein Entwurf")
        if (root.optBoolean("prerelease", false)) return ReleaseLookup(null, "Release ist eine Vorabversion")

        val tag = root.optString("tag_name").trim()
        if (tag.isEmpty()) return ReleaseLookup(null, "Release ohne Tag")
        val versionName = versionFromTag(tag).take(200)
        if (versionName.isEmpty()) return ReleaseLookup(null, "Tag ohne Versionsangabe")

        val asset = apkAssets(target, root.optJSONArray("assets"))
            ?: return ReleaseLookup(null, "kein eindeutiges .apk-Asset im Release")
        val digest = asset.optString("digest").trim()
        if (!digest.startsWith("sha256:", ignoreCase = true)) {
            return ReleaseLookup(null, "Asset ohne sha256-Digest")
        }
        val sha256 = digest.substringAfter(':').trim()
        if (!SHA256_HEX.matches(sha256)) return ReleaseLookup(null, "Asset-Digest ist kein SHA-256")
        val sizeBytes = asset.optLong("size", 0L)
        if (sizeBytes <= 0 || sizeBytes > ApkVerification.MAX_APK_BYTES) {
            return ReleaseLookup(null, "Asset-Größe unplausibel ($sizeBytes Bytes)")
        }
        val downloadUrl = asset.optString("browser_download_url").trim()
        try {
            ApkVerification.requireHttpsUrl(downloadUrl)
        } catch (e: SecurityException) {
            return ReleaseLookup(null, e.message ?: "Download-Adresse ist kein https")
        }

        val body = root.optString("body")
        return ReleaseLookup(
            CatalogEntry(
                id = target.id,
                displayName = target.displayName,
                packageName = target.packageName,
                versionName = versionName,
                versionCode = versionCodeFrom(body),
                sizeBytes = sizeBytes,
                sha256 = sha256.lowercase(),
                downloadUrl = downloadUrl,
                changelog = body.take(MAX_CHANGELOG),
                signerSha256 = signer,
                minVersionCode = 0,
            )
        )
    }

    /**
     * `versionCode` steht in den Release-Notizen unserer Workflows (`… (versionCode 1) …`).
     * Fehlt die Angabe, bleibt der Eintrag gültig: Version und Downgrade-Schutz entscheiden dann
     * über die APK selbst (siehe [ApkVerification.requirePackageAndVersion]).
     */
    fun versionCodeFrom(body: String): Long =
        VERSION_CODE.find(body)?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: 0L

    /**
     * Genau ein `.apk`-Asset. Liegt neben dem neuen `<app>-<version>.apk` noch ein altes
     * `app-release.apk` im selben Release, gewinnt das Asset mit dem Namensanfang der App;
     * passen mehrere oder keines, gibt es keinen Eintrag.
     */
    private fun apkAssets(target: InstallTarget, assets: JSONArray?): JSONObject? {
        if (assets == null) return null
        val apks = (0 until assets.length())
            .mapNotNull { assets.opt(it) as? JSONObject }
            .filter { it.optString("name").endsWith(".apk", ignoreCase = true) && !it.optBoolean("external", false) }
        apks.singleOrNull()?.let { return it }
        return apks.filter { it.optString("name").startsWith("${target.id}-", ignoreCase = true) }.singleOrNull()
    }
}
