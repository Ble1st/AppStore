package de.ble1st.appstore.data

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.util.Log
import java.security.MessageDigest

/**
 * Signaturzertifikat dieses Stores in Erfahrung bringen. Der Wert ist die Grundlage der
 * Signatur-Policy ([InstallTargetPolicy]): Suite-Apps müssen mit genau diesem Schlüssel signiert
 * sein, weil der Store sie sonst nicht als Update derselben App installieren könnte.
 *
 * Maßgeblich ist das **aktuell** signierende Zertifikat: Nach einer Schlüsselrotation mit Lineage
 * steht in der Historie zusätzlich das alte Zertifikat, und APKs der Suite tragen den neuen
 * Schlüssel. `null` bei Zweifeln (kein Zertifikat, mehrere Signierer, nicht lesbar) – der Aufrufer
 * lehnt dann ab.
 */
object AppSigner {
    fun selfSha256(context: Context): String? {
        val certificate = currentCertificate(context) ?: return null
        return ApkVerification.toHex(
            MessageDigest.getInstance("SHA-256").digest(certificate.toByteArray())
        ).lowercase()
    }

    private fun currentCertificate(context: Context): Signature? {
        val pm = context.packageManager
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo ?: return null
                if (signingInfo.hasMultipleSigners()) {
                    Log.w(TAG, "App Store trägt mehrere Signierer – Signaturprüfung nicht möglich")
                    return null
                }
                signingInfo.signingCertificateHistory.lastOrNull()
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
                    ?.singleOrNull()
            }
        } catch (e: PackageManager.NameNotFoundException) {
            Log.e(TAG, "Eigenes Paket nicht lesbar", e)
            null
        }
    }

    private const val TAG = "AppSigner"
}
