package de.ble1st.appstore

import de.ble1st.appstore.data.CatalogEntry
import de.ble1st.appstore.data.InstallTargetPolicy
import de.ble1st.appstore.data.InstallTargets
import de.ble1st.appstore.data.SignerRejection
import de.ble1st.appstore.data.SignerSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val BETRACHTER = "de.ble1st.betrachter"
private const val GALERIE = "de.ble1st.galerie"
private const val KALENDER = "de.ble1st.kalender"
private const val TELEFON = "de.ble1st.telefon"
private const val VIGIL = "de.ble1st.vigil"

private fun entry(packageName: String, signerSha256: String) = CatalogEntry(
    id = packageName.substringAfterLast('.'),
    displayName = "Test",
    packageName = packageName,
    versionName = "1.0",
    versionCode = 10,
    sizeBytes = 1000,
    sha256 = "ef".repeat(32),
    downloadUrl = "https://beispiel.de/app.apk",
    signerSha256 = signerSha256,
    minVersionCode = 1,
)

private val APPSTORE_SIGNER = "ab".repeat(32)
private val VIGIL_SIGNER = InstallTargets.VIGIL_SIGNER_SHA256
private val OTHER_SIGNER = "cd".repeat(32)

/**
 * Die Signatur-Policy der Installationsziele: Suite-Apps müssen wie der App Store signiert sein,
 * Vigil wie sein festgenageltes Release-Zertifikat – und niemand sonst darf mitspielen.
 */
class InstallTargetPolicyTest {
    private fun verdict(packageName: String, signer: String, appStore: String? = APPSTORE_SIGNER) =
        InstallTargetPolicy.rejectionFor(entry(packageName, signer), appStore)

    @Test
    fun `Suite-App mit Signatur des Stores ist erlaubt`() {
        assertNull(verdict(GALERIE, APPSTORE_SIGNER))
    }

    @Test
    fun `Suite-App mit Vigil-Signatur wird abgelehnt`() {
        assertEquals(SignerRejection.FOREIGN_SIGNER, verdict(KALENDER, VIGIL_SIGNER))
    }

    @Test
    fun `Suite-App ohne ermittelbare Store-Signatur wird abgelehnt`() {
        assertEquals(SignerRejection.APPSTORE_SIGNER_UNKNOWN, verdict(GALERIE, APPSTORE_SIGNER, appStore = null))
    }

    @Test
    fun `Vigil mit festgenagelter Signatur ist erlaubt`() {
        assertNull(verdict(VIGIL, VIGIL_SIGNER))
    }

    @Test
    fun `Vigil mit Store-Signatur wird abgelehnt`() {
        assertEquals(SignerRejection.FOREIGN_SIGNER, verdict(VIGIL, APPSTORE_SIGNER))
    }

    @Test
    fun `Vigil mit fremder Signatur wird abgelehnt`() {
        assertEquals(SignerRejection.FOREIGN_SIGNER, verdict(VIGIL, OTHER_SIGNER))
    }

    @Test
    fun `unbekanntes Paket ist kein Installationsziel`() {
        assertEquals(SignerRejection.NOT_A_TARGET, verdict("de.fremd.app", APPSTORE_SIGNER))
    }

    @Test
    fun `fehlender oder kaputter Signierer wird nicht uebersprungen`() {
        assertEquals(SignerRejection.MALFORMED_SIGNER, verdict(GALERIE, ""))
        assertEquals(SignerRejection.MALFORMED_SIGNER, verdict(VIGIL, "nicht-hex"))
    }

    @Test
    fun `Schreibweise des Fingerabdrucks ist egal`() {
        val mitDoppelpunkten = APPSTORE_SIGNER.chunked(2).joinToString(":").uppercase()
        assertNull(verdict(TELEFON, mitDoppelpunkten))
    }

    @Test
    fun `requireAllowed wirft bei fremder Signatur`() {
        try {
            InstallTargetPolicy.requireAllowed(entry(BETRACHTER, OTHER_SIGNER), APPSTORE_SIGNER)
            throw AssertionError("SecurityException erwartet")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains(BETRACHTER))
        }
    }
}

/** Die Liste selbst: eindeutig, vollständig und mit genau einer erlaubten Ausnahme. */
class InstallTargetsListTest {
    @Test
    fun `nur Vigil weicht vom Store-Schluessel ab`() {
        val abweichend = InstallTargets.all.filter { it.signerSource != SignerSource.APPSTORE }
        assertEquals(listOf(VIGIL), abweichend.map { it.packageName })
        val suites = InstallTargets.all.filter { it.signerSource == SignerSource.APPSTORE }
        assertEquals(InstallTargets.all.size - 1, suites.size)
        suites.forEach { assertNull(it.pinnedSignerSha256) }
    }

    @Test
    fun `Ziele sind eindeutig und vollstaendig benannt`() {
        assertEquals(InstallTargets.all.size, InstallTargets.all.map { it.id }.distinct().size)
        assertEquals(InstallTargets.all.size, InstallTargets.all.map { it.packageName }.distinct().size)
        InstallTargets.all.forEach { target ->
            assertEquals(target, InstallTargets.forPackage(target.packageName))
            assertTrue(target.packageName.startsWith("de.ble1st."))
            assertTrue(target.repository.isNotBlank())
        }
    }

    @Test
    fun `Vigil-Fingerabdruck ist ein normalisierter SHA-256`() {
        assertEquals(VIGIL_SIGNER, InstallTargetPolicy.normalizeSha256(VIGIL_SIGNER))
        assertEquals(64, VIGIL_SIGNER.length)
        assertEquals(VIGIL_SIGNER.lowercase(), VIGIL_SIGNER)
    }
}
