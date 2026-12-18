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

/**
 * Die Signatur-Policy der Installationsziele: Suite-Apps müssen wie der App Store signiert sein,
 * Vigil wie sein festgenageltes Release-Zertifikat – und niemand sonst darf mitspielen.
 */
class InstallTargetPolicyTest {
    private val appStoreSigner = "ab".repeat(32)
    private val vigilSigner = InstallTargets.VIGIL_SIGNER_SHA256
    private val otherSigner = "cd".repeat(32)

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

    @Test
    fun `Suite-App mit Signatur des Stores ist erlaubt`() {
        assertNull(InstallTargetPolicy.rejectionFor(entry("de.ble1st.galerie", appStoreSigner), appStoreSigner))
    }

    @Test
    fun `Suite-App mit Vigil-Signatur wird abgelehnt`() {
        assertEquals(
            SignerRejection.FOREIGN_SIGNER,
            InstallTargetPolicy.rejectionFor(entry("de.ble1st.kalender", vigilSigner), appStoreSigner),
        )
    }

    @Test
    fun `Suite-App ohne ermittelbare Store-Signatur wird abgelehnt`() {
        assertEquals(
            SignerRejection.APPSTORE_SIGNER_UNKNOWN,
            InstallTargetPolicy.rejectionFor(entry("de.ble1st.galerie", appStoreSigner), null),
        )
    }

    @Test
    fun `Vigil mit festgenagelter Signatur ist erlaubt`() {
        assertNull(InstallTargetPolicy.rejectionFor(entry("de.ble1st.vigil", vigilSigner), appStoreSigner))
    }

    @Test
    fun `Vigil mit Store-Signatur wird abgelehnt`() {
        assertEquals(
            SignerRejection.FOREIGN_SIGNER,
            InstallTargetPolicy.rejectionFor(entry("de.ble1st.vigil", appStoreSigner), appStoreSigner),
        )
    }

    @Test
    fun `Vigil mit fremder Signatur wird abgelehnt`() {
        assertEquals(
            SignerRejection.FOREIGN_SIGNER,
            InstallTargetPolicy.rejectionFor(entry("de.ble1st.vigil", otherSigner), appStoreSigner),
        )
    }

    @Test
    fun `unbekanntes Paket ist kein Installationsziel`() {
        assertEquals(
            SignerRejection.NOT_A_TARGET,
            InstallTargetPolicy.rejectionFor(entry("de.fremd.app", appStoreSigner), appStoreSigner),
        )
    }

    @Test
    fun `fehlender oder kaputter Signierer wird nicht übersprungen`() {
        assertEquals(
            SignerRejection.MALFORMED_SIGNER,
            InstallTargetPolicy.rejectionFor(entry("de.ble1st.galerie", ""), appStoreSigner),
        )
        assertEquals(
            SignerRejection.MALFORMED_SIGNER,
            InstallTargetPolicy.rejectionFor(entry("de.ble1st.vigil", "nicht-hex"), appStoreSigner),
        )
    }

    @Test
    fun `Schreibweise des Fingerabdrucks ist egal`() {
        val mitDoppelpunkten = appStoreSigner.chunked(2).joinToString(":").uppercase()
        assertNull(InstallTargetPolicy.rejectionFor(entry("de.ble1st.telefon", mitDoppelpunkten), appStoreSigner))
    }

    @Test
    fun `requireAllowed wirft bei fremder Signatur`() {
        try {
            InstallTargetPolicy.requireAllowed(entry("de.ble1st.galerie", otherSigner), appStoreSigner)
            throw AssertionError("SecurityException erwartet")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("de.ble1st.galerie"))
        }
    }

    @Test
    fun `nur Vigil weicht vom Store-Schluessel ab`() {
        val abweichend = InstallTargets.all.filter { it.signerSource != SignerSource.APPSTORE }
        assertEquals(listOf("de.ble1st.vigil"), abweichend.map { it.packageName })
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
        assertEquals(vigilSigner, InstallTargetPolicy.normalizeSha256(InstallTargets.VIGIL_SIGNER_SHA256))
        assertEquals(64, vigilSigner.length)
        assertEquals(vigilSigner.lowercase(), vigilSigner)
    }
}
