package de.ble1st.appstore

import de.ble1st.appstore.data.ApkSizeMismatchException
import de.ble1st.appstore.data.ApkVerification
import de.ble1st.appstore.data.CatalogEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ApkVerificationTest {
    private val hashA = "a".repeat(64)
    private val signer = "b".repeat(64)

    private fun entry(
        sha256: String = hashA,
        signerSha256: String = signer,
        downloadUrl: String = "https://beispiel.de/app.apk",
        sizeBytes: Long = 1000,
        packageName: String = "de.ble1st.galerie",
    ) = CatalogEntry(
        id = "x", displayName = "X", packageName = packageName, versionName = "1.0", versionCode = 10,
        sizeBytes = sizeBytes, sha256 = sha256, downloadUrl = downloadUrl,
        signerSha256 = signerSha256, minVersionCode = 5,
    )

    @Test fun `gültiger Eintrag wird akzeptiert`() = ApkVerification.requireInstallable(entry())

    @Test(expected = SecurityException::class)
    fun `leerer signerSha256 wird abgelehnt statt übersprungen`() = ApkVerification.requireInstallable(entry(signerSha256 = ""))

    @Test(expected = SecurityException::class)
    fun `ungültiger Hash wird abgelehnt`() = ApkVerification.requireInstallable(entry(sha256 = "1234"))

    @Test(expected = SecurityException::class)
    fun `http-Download wird abgelehnt`() = ApkVerification.requireInstallable(entry(downloadUrl = "http://beispiel.de/app.apk"))

    @Test(expected = SecurityException::class)
    fun `file-URL wird abgelehnt`() { ApkVerification.requireHttpsUrl("file:///sdcard/app.apk") }

    @Test(expected = SecurityException::class)
    fun `Größe null wird abgelehnt`() = ApkVerification.requireInstallable(entry(sizeBytes = 0))

    @Test(expected = SecurityException::class)
    fun `zu große APK wird abgelehnt`() = ApkVerification.requireInstallable(entry(sizeBytes = ApkVerification.MAX_APK_BYTES + 1))

    @Test(expected = SecurityException::class)
    fun `ungültiger Paketname wird abgelehnt`() = ApkVerification.requireInstallable(entry(packageName = "../evil"))

    @Test fun `Hash-Vergleich ignoriert Groß-Klein`() = ApkVerification.requireSha256Match(hashA.uppercase(), hashA)

    @Test(expected = SecurityException::class)
    fun `Hash-Abweichung wird abgelehnt`() = ApkVerification.requireSha256Match("c".repeat(64), hashA)

    @Test fun `Signierer in Historie wird akzeptiert`() =
        ApkVerification.requireSigner(false, listOf("c".repeat(64), signer.uppercase()), signer)

    @Test(expected = SecurityException::class)
    fun `fremder Signierer wird abgelehnt`() = ApkVerification.requireSigner(false, listOf("c".repeat(64)), signer)

    @Test(expected = SecurityException::class)
    fun `leerer erwarteter Signierer wird abgelehnt`() = ApkVerification.requireSigner(false, listOf(signer), "")

    @Test(expected = SecurityException::class)
    fun `mehrere Signierer werden abgelehnt`() = ApkVerification.requireSigner(true, listOf(signer), signer)

    @Test(expected = SecurityException::class)
    fun `leere Historie wird abgelehnt`() = ApkVerification.requireSigner(false, emptyList(), signer)

    @Test fun `passende Version wird akzeptiert`() =
        ApkVerification.requirePackageAndVersion("de.ble1st.galerie", 10, entry(), installedVersionCode = 9)

    @Test(expected = SecurityException::class)
    fun `falscher Paketname in APK wird abgelehnt`() =
        ApkVerification.requirePackageAndVersion("com.evil", 10, entry(), null)

    @Test(expected = SecurityException::class)
    fun `Downgrade wird abgelehnt`() =
        ApkVerification.requirePackageAndVersion("de.ble1st.galerie", 10, entry(), installedVersionCode = 11)

    @Test(expected = SecurityException::class)
    fun `Version unter Mindestversion wird abgelehnt`() =
        ApkVerification.requirePackageAndVersion("de.ble1st.galerie", 4, entry().copy(versionCode = 4), null)

    @Test(expected = SecurityException::class)
    fun `Version abweichend vom Katalog wird abgelehnt`() =
        ApkVerification.requirePackageAndVersion("de.ble1st.galerie", 11, entry(), null)

    @Test fun `copyExactly kopiert exakt die angekündigte Menge`() {
        val data = ByteArray(200_000) { it.toByte() }
        val out = ByteArrayOutputStream()
        assertEquals(data.size.toLong(), ApkVerification.copyExactly(ByteArrayInputStream(data), out, data.size.toLong()))
        assertArrayEquals(data, out.toByteArray())
    }

    @Test(expected = ApkSizeMismatchException::class)
    fun `copyExactly bricht bei zu vielen Bytes ab`() {
        ApkVerification.copyExactly(ByteArrayInputStream(ByteArray(101)), ByteArrayOutputStream(), 100)
    }

    @Test(expected = ApkSizeMismatchException::class)
    fun `copyExactly erkennt unvollständigen Download`() {
        ApkVerification.copyExactly(ByteArrayInputStream(ByteArray(99)), ByteArrayOutputStream(), 100)
    }
}

/**
 * Einträge aus GitHub-Releases kennen ihren Versionscode nicht immer (die Notizen nennen ihn nur,
 * wenn der Workflow ihn mitschreibt). Dann entscheidet die APK selbst – die übrigen Prüfungen
 * bleiben Pflicht.
 */
class ApkVersionUnbekanntTest {
    private fun eintrag(versionCode: Long, minVersionCode: Long = 5) = CatalogEntry(
        id = "x", displayName = "X", packageName = "de.ble1st.galerie", versionName = "1.0",
        versionCode = versionCode, sizeBytes = 1000, sha256 = "a".repeat(64),
        downloadUrl = "https://beispiel.de/app.apk", signerSha256 = "b".repeat(64),
        minVersionCode = minVersionCode,
    )

    @Test
    fun `ohne Versionscode im Eintrag zaehlt die Version der APK`() {
        ApkVerification.requirePackageAndVersion(
            "de.ble1st.galerie", 7, eintrag(versionCode = 0), installedVersionCode = 5
        )
        ApkVerification.requirePackageAndVersion(
            "de.ble1st.galerie", 7, eintrag(versionCode = 0), installedVersionCode = null
        )
    }

    @Test(expected = SecurityException::class)
    fun `ohne Versionscode bleibt der Downgrade-Schutz`() = ApkVerification.requirePackageAndVersion(
        "de.ble1st.galerie", 4, eintrag(versionCode = 0, minVersionCode = 0), installedVersionCode = 5
    )

    @Test(expected = SecurityException::class)
    fun `ohne Versionscode gilt weiter die Mindestversion`() = ApkVerification.requirePackageAndVersion(
        "de.ble1st.galerie", 4, eintrag(versionCode = 0), installedVersionCode = null
    )
}
