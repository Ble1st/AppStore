package de.ble1st.appstore

import com.google.crypto.tink.subtle.Ed25519Sign
import de.ble1st.appstore.data.CatalogFormatException
import de.ble1st.appstore.data.CatalogKeyMissingException
import de.ble1st.appstore.data.CatalogReplayException
import de.ble1st.appstore.data.CatalogSignatureException
import de.ble1st.appstore.data.CatalogTransportException
import de.ble1st.appstore.data.CatalogVerification
import de.ble1st.appstore.data.HttpsFetcher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Base64

class CatalogVerificationTest {
    private val keyPair = Ed25519Sign.KeyPair.newKeyPair()
    private val otherKeyPair = Ed25519Sign.KeyPair.newKeyPair()
    private val minTimestamp = 1_790_208_000L

    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    private fun app(
        id: String = "galerie",
        packageName: String = "de.ble1st.galerie",
        extra: String = "",
        versionCode: String = "12",
        downloadUrl: String = "https://server.example/galerie.apk",
    ) = """
        {"id":"$id","displayName":"Galerie","packageName":"$packageName","versionName":"1.2",
         "versionCode":$versionCode,"sizeBytes":8400000,"sha256":"$hashA","signerSha256":"$hashB",
         "downloadUrl":"$downloadUrl"$extra}
    """.trimIndent()

    private fun catalog(timestamp: Long = minTimestamp + 100, apps: String = app(), formatVersion: Int = 1) =
        """{"formatVersion":$formatVersion,"timestamp":$timestamp,"apps":[$apps]}""".toByteArray()

    private fun sign(bytes: ByteArray, pair: Ed25519Sign.KeyPair = keyPair): ByteArray =
        Base64.getEncoder().encodeToString(Ed25519Sign(pair.privateKey).sign(bytes)).plus("\n").toByteArray()

    private fun verify(bytes: ByteArray, sig: ByteArray = sign(bytes), lastAccepted: Long? = null, key: ByteArray? = keyPair.publicKey) =
        CatalogVerification.verifyAndParse(key, bytes, sig, lastAccepted, minTimestamp)

    @Test
    fun `gültig signierter Katalog wird angenommen`() {
        val bytes = catalog(apps = app(extra = ""","minVersionCode":10,"changelog":"## 1.2""""))
        val result = verify(bytes)
        assertEquals(minTimestamp + 100, result.timestamp)
        assertEquals(1, result.entries.size)
        assertEquals("de.ble1st.galerie", result.entries[0].packageName)
        assertEquals(10L, result.entries[0].minVersionCode)
        assertEquals(hashB, result.entries[0].signerSha256)
    }

    @Test
    fun `leerer Katalog ist gültig`() {
        assertEquals(0, verify(catalog(apps = "")).entries.size)
    }

    @Test
    fun `manipulierte Bytes werden abgelehnt`() {
        val bytes = catalog()
        val sig = sign(bytes)
        val tampered = String(bytes).replace("galerie.apk", "boese.apk").toByteArray()
        assertThrows(CatalogSignatureException::class.java) { verify(tampered, sig) }
    }

    @Test
    fun `Signatur mit fremdem Schlüssel wird abgelehnt`() {
        val bytes = catalog()
        assertThrows(CatalogSignatureException::class.java) { verify(bytes, sign(bytes, otherKeyPair)) }
    }

    @Test
    fun `kaputte oder falsch lange Signaturdatei wird abgelehnt`() {
        val bytes = catalog()
        assertThrows(CatalogSignatureException::class.java) { verify(bytes, "kein base64!".toByteArray()) }
        assertThrows(CatalogSignatureException::class.java) {
            verify(bytes, Base64.getEncoder().encode(ByteArray(32)))
        }
    }

    @Test
    fun `ohne eingebauten Schlüssel bleibt alles zu`() {
        val bytes = catalog()
        assertThrows(CatalogKeyMissingException::class.java) { verify(bytes, key = null) }
    }

    @Test
    fun `Signatur wird vor dem Parsen geprüft`() {
        // Kein JSON, aber auch keine gültige Signatur: es muss der Signaturfehler kommen.
        val garbage = "{kaputt".toByteArray()
        assertThrows(CatalogSignatureException::class.java) { verify(garbage, sign(catalog())) }
    }

    @Test
    fun `älterer Zeitstempel als zuletzt akzeptiert ist Replay`() {
        val bytes = catalog(timestamp = minTimestamp + 50)
        val e = assertThrows(CatalogReplayException::class.java) { verify(bytes, lastAccepted = minTimestamp + 100) }
        assertEquals(minTimestamp + 100, e.required)
    }

    @Test
    fun `gleicher Zeitstempel darf erneut geladen werden`() {
        val bytes = catalog(timestamp = minTimestamp + 100)
        assertEquals(minTimestamp + 100, verify(bytes, lastAccepted = minTimestamp + 100).timestamp)
    }

    @Test
    fun `eingebauter Mindestwert gilt auch ohne gespeicherten Stand`() {
        val bytes = catalog(timestamp = minTimestamp - 1)
        assertThrows(CatalogReplayException::class.java) { verify(bytes, lastAccepted = null) }
    }

    @Test
    fun `ungültige Felder werden abgelehnt`() {
        val bad = listOf(
            catalog(formatVersion = 2),
            catalog(apps = app(versionCode = "\"12\"")),
            catalog(apps = app(versionCode = "12.5")),
            catalog(apps = app(versionCode = "0")),
            catalog(apps = app(downloadUrl = "http://server.example/galerie.apk")),
            catalog(apps = app(packageName = "keinpaket")),
            catalog(apps = app(extra = ""","minVersionCode":13""")),
            catalog(apps = app(id = "böse id")),
            catalog(apps = app() + "," + app(id = "zweite")),
            """{"formatVersion":1,"timestamp":${minTimestamp + 1}}""".toByteArray(),
            """{"formatVersion":1,"apps":[]}""".toByteArray(),
            """[1,2,3]""".toByteArray(),
            app().replace("\"sha256\":\"$hashA\",", "").let { catalog(apps = it) },
        )
        bad.forEachIndexed { index, bytes ->
            try {
                verify(bytes)
                throw AssertionError("Fall $index wurde fälschlich angenommen: ${String(bytes)}")
            } catch (e: CatalogFormatException) {
                // erwartet
            }
        }
    }

    @Test
    fun `Schlüssel als Hex und Base64 lesbar, sonst null`() {
        val raw = keyPair.publicKey
        val hex = raw.joinToString("") { "%02x".format(it) }
        assertArrayEquals(raw, CatalogVerification.decodePublicKey(hex))
        assertArrayEquals(raw, CatalogVerification.decodePublicKey(Base64.getEncoder().encodeToString(raw)))
        assertNull(CatalogVerification.decodePublicKey(""))
        assertNull(CatalogVerification.decodePublicKey("abcd"))
        assertNull(CatalogVerification.decodePublicKey(Base64.getEncoder().encodeToString(ByteArray(16))))
    }

    @Test
    fun `Lesen mit Größengrenze bricht bei Überlänge ab`() {
        val data = ByteArray(100) { 1 }
        assertEquals(100, HttpsFetcher.readLimited(data.inputStream(), 100).size)
        assertThrows(CatalogTransportException::class.java) { HttpsFetcher.readLimited(data.inputStream(), 99) }
    }

    /** Testvektor aus tools/catalog_tool.py (Python/cryptography, fester Schlüssel) – stellt sicher,
     * dass Werkzeug und App dieselben Bytes, dasselbe Signaturformat und dasselbe Schlüsselformat meinen. */
    @Test
    fun `mit catalog_tool signierter Katalog wird in der App angenommen`() {
        val pub = CatalogVerification.decodePublicKey("A6EHv/POEL4dcN0Y50vAmWfk1jCbpQ1fHdyGZBJVMbg=")
        val sig = "aEereATpJdZbjfNUaDYIuwM7hcjaizRBPoMMTqC74UfRc/G3jcznP2GYSCnHefywDKVw1l2gyYFLjgIZqcYcAQ==\n".toByteArray()
        val bytes = ("{\"formatVersion\":1,\"timestamp\":1790300000,\"apps\":[{\"id\":\"galerie\",\"displayName\":\"Galerie\"," +
            "\"packageName\":\"de.ble1st.galerie\",\"versionName\":\"1.2\",\"versionCode\":12,\"sizeBytes\":8400000," +
            "\"sha256\":\"$hashA\",\"signerSha256\":\"$hashB\"," +
            "\"downloadUrl\":\"https://server.example/galerie.apk\",\"changelog\":\"Ä\"}]}").toByteArray(Charsets.UTF_8)
        val result = CatalogVerification.verifyAndParse(pub, bytes, sig, null, minTimestamp)
        assertEquals(1_790_300_000L, result.timestamp)
        assertEquals("Ä", result.entries.single().changelog)
    }
}
