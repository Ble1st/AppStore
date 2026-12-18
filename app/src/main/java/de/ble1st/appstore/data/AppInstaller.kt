package de.ble1st.appstore.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * Installiert eine App aus dem Katalog über die PackageInstaller-Session-API. Alle Prüfungen
 * laufen auf den Session-Bytes (also genau dem, was installiert wird) und sind fail-closed, siehe
 * [ApkVerification]. Vor `commit()` gilt ausnahmslos: Hash, Signierer, Paketname und Version
 * stimmen – sonst `abandon()`.
 *
 * Zusätzlich gilt die Signatur-Policy der Installationsziele: Suite-Apps müssen mit dem Zertifikat
 * dieses Stores signiert sein, Vigil mit seinem festgenagelten Release-Zertifikat
 * ([InstallTargetPolicy]). Der Katalog selbst stammt aus einem signierten, gegen Replay geschützten
 * Abruf ([CatalogRepository]).
 */
class AppInstaller(private val context: Context) {

    /**
     * Lädt, prüft und übergibt die APK an das System. Liefert die Session-ID; das endgültige
     * Ergebnis kommt asynchron über [InstallReceiver] → [InstallEvents.awaitResult].
     */
    // Der Catch unten verwirft nur die Session und wirft unveraendert weiter – dafuer muss jede
    // Ausnahme (auch die des Paketinstallers) durchgehen, daher bewusst die breite Fassung.
    @Suppress("TooGenericExceptionCaught")
    suspend fun installApp(entry: CatalogEntry): Int = withContext(Dispatchers.IO) {
        ApkVerification.requireInstallable(entry)
        InstallTargetPolicy.requireAllowed(entry, AppSigner.selfSha256(context))

        val packageInstaller = context.packageManager.packageInstaller
        val sessionParams = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)

        sessionParams.setAppPackageName(entry.packageName)
        sessionParams.setSize(entry.sizeBytes)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            sessionParams.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            sessionParams.setPackageSource(PackageInstaller.PACKAGE_SOURCE_STORE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            sessionParams.setRequestUpdateOwnership(true)
        }

        val sessionId = packageInstaller.createSession(sessionParams)
        Log.i(TAG, "Session $sessionId für ${entry.packageName} ${entry.versionName} angelegt")
        var session: PackageInstaller.Session? = null
        try {
            session = packageInstaller.openSession(sessionId)

            downloadToSession(session, entry)

            verifySessionBytes(session, entry)
            verifyApkInfo(session, entry)

            // Explizites Ziel: FLAG_MUTABLE ist nötig, weil das System Status-Extras einträgt;
            // die Komponente kann dabei nicht umgebogen werden.
            val intent = Intent(context, InstallReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                sessionId,
                intent,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            session.commit(pendingIntent.intentSender)
            Log.i(TAG, "Session $sessionId geprüft und übergeben")
            sessionId
        } catch (e: Exception) {
            Log.e(TAG, "Session $sessionId für ${entry.packageName} verworfen", e)
            session?.abandon()
            throw e
        } finally {
            session?.close()
        }
    }

    private fun downloadToSession(session: PackageInstaller.Session, entry: CatalogEntry) {
        val url = ApkVerification.requireHttpsUrl(entry.downloadUrl).toURL()
        val connection = url.openConnection() as? HttpsURLConnection
            ?: throw SecurityException("Keine HTTPS-Verbindung für ${entry.downloadUrl}")
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            // Weiterleitungen folgt HttpURLConnection nie von https auf http; zur Sicherheit wird
            // die tatsächlich erreichte Adresse nach dem Verbindungsaufbau erneut geprüft.
            connection.instanceFollowRedirects = true
            connection.connect()

            if (connection.responseCode != HttpsURLConnection.HTTP_OK) {
                throw IOException("APK-Download fehlgeschlagen, HTTP ${connection.responseCode}")
            }
            if (!connection.url.protocol.equals("https", ignoreCase = true)) {
                throw SecurityException("Download wurde auf eine unverschlüsselte Adresse umgeleitet")
            }
            val announced = connection.contentLengthLong
            if (announced >= 0 && announced != entry.sizeBytes) {
                throw ApkSizeMismatchException("Server kündigt $announced Bytes an, Katalog ${entry.sizeBytes}")
            }

            connection.inputStream.use { inputStream ->
                session.openWrite("base.apk", 0, entry.sizeBytes).use { outputStream ->
                    ApkVerification.copyExactly(inputStream, outputStream, entry.sizeBytes)
                    session.fsync(outputStream)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun verifySessionBytes(session: PackageInstaller.Session, entry: CatalogEntry) {
        val md = MessageDigest.getInstance("SHA-256")
        session.openRead("base.apk").use { inputStream ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                md.update(buffer, 0, bytesRead)
            }
        }
        ApkVerification.requireSha256Match(ApkVerification.toHex(md.digest()), entry.sha256)
    }

    private fun verifyApkInfo(session: PackageInstaller.Session, entry: CatalogEntry) {
        val tempFile = File.createTempFile("verify", ".apk", context.cacheDir)
        try {
            session.openRead("base.apk").use { inputStream ->
                tempFile.outputStream().use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            }

            @Suppress("DEPRECATION")
            val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
            val packageInfo = context.packageManager.getPackageArchiveInfo(tempFile.absolutePath, flags)
                ?: throw SecurityException("APK konnte nicht gelesen werden")

            // Nur Pakete aus <queries> im Manifest (bzw. selbst installierte) sind sichtbar; für
            // alle anderen verhindert das System Downgrades ohnehin selbst.
            val installedVersion = try {
                PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(entry.packageName, 0))
            } catch (e: PackageManager.NameNotFoundException) {
                null
            }
            ApkVerification.requirePackageAndVersion(packageInfo.packageName, PackageInfoCompat.getLongVersionCode(packageInfo), entry, installedVersion)

            // SigningInfo (inkl. Rotationshistorie) gibt es erst ab Android 9; minSdk ist 26. Auf
            // Android 8.x bleibt nur das alte signatures-Feld – ohne Historie, dafür mit derselben
            // fail-closed-Prüfung. Früher lief der API-28-Zugriff hier ungeschützt (Absturz auf 8.x).
            val (multipleSigners, certificates) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = packageInfo.signingInfo ?: throw SecurityException("APK ohne Signaturinformationen")
                val multiple = signingInfo.hasMultipleSigners()
                multiple to if (multiple) emptyList() else signingInfo.signingCertificateHistory.toList()
            } else {
                @Suppress("DEPRECATION")
                val signatures = packageInfo.signatures ?: throw SecurityException("APK ohne Signaturinformationen")
                (signatures.size > 1) to signatures.toList()
            }
            val history = if (multipleSigners) emptyList() else certificates.map { cert ->
                ApkVerification.toHex(MessageDigest.getInstance("SHA-256").digest(cert.toByteArray()))
            }
            ApkVerification.requireSigner(multipleSigners, history, entry.signerSha256)
        } finally {
            tempFile.delete()
        }
    }

    private companion object {
        const val TAG = "AppInstaller"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
    }
}
