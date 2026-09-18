package de.ble1st.appstore.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class AppInstaller(private val context: Context) {

    suspend fun installApp(entry: CatalogEntry) = withContext(Dispatchers.IO) {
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
        var session: PackageInstaller.Session? = null
        try {
            session = packageInstaller.openSession(sessionId)

            // Download to session
            downloadToSession(session, entry)

            // Verify
            verifySessionBytes(session, entry)
            verifyApkInfo(session, entry)

            // Commit
            val intent = Intent(context, InstallReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                sessionId,
                intent,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            session.commit(pendingIntent.intentSender)

        } catch (e: Exception) {
            session?.abandon()
            throw e
        } finally {
            session?.close()
        }
    }

    private fun downloadToSession(session: PackageInstaller.Session, entry: CatalogEntry) {
        val url = URL(entry.downloadUrl)
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connect()

        if (connection.responseCode != HttpURLConnection.HTTP_OK) {
            throw IOException("Failed to download apk, HTTP ${connection.responseCode}")
        }

        connection.inputStream.use { inputStream ->
            session.openWrite("base.apk", 0, entry.sizeBytes).use { outputStream ->
                inputStream.copyTo(outputStream)
                session.fsync(outputStream)
            }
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
        val calculatedSha256 = md.digest().joinToString("") { "%02x".format(it) }
        if (!calculatedSha256.equals(entry.sha256, ignoreCase = true)) {
            throw SecurityException("Hash mismatch! Expected ${entry.sha256}, got $calculatedSha256")
        }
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
                ?: throw SecurityException("Failed to parse APK")

            if (packageInfo.packageName != entry.packageName) {
                throw SecurityException("Package name mismatch")
            }
            if (packageInfo.longVersionCode < entry.minVersionCode) {
                throw SecurityException("Version code ${packageInfo.longVersionCode} < minVersionCode ${entry.minVersionCode}")
            }

            // Check if installed version is higher
            try {
                val installedInfo = context.packageManager.getPackageInfo(entry.packageName, 0)
                if (packageInfo.longVersionCode < installedInfo.longVersionCode) {
                    throw SecurityException("Downgrade not allowed")
                }
            } catch (e: PackageManager.NameNotFoundException) {
                // Not installed, that's fine
            }

            val signingInfo = packageInfo.signingInfo ?: throw SecurityException("No signing info")
            if (signingInfo.hasMultipleSigners()) {
                throw SecurityException("Multiple signers not allowed")
            }

            val signers = signingInfo.signingCertificateHistory.map { cert ->
                MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            }

            if (entry.signerSha256.isNotEmpty() && !signers.any { it.equals(entry.signerSha256, ignoreCase = true) }) {
                throw SecurityException("Required signer not found in history")
            }

        } finally {
            tempFile.delete()
        }
    }
}
