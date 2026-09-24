package de.ble1st.appstore.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import androidx.core.content.IntentCompat

/**
 * Empfängt die Status-Rückmeldungen der PackageInstaller-Sessions (nicht exportiert, nur Ziel des
 * expliziten PendingIntents aus [AppInstaller]). Früher wurde hier nur geloggt: Ohne das Recht auf
 * stille Updates meldet das System aber STATUS_PENDING_USER_ACTION und wartet auf den
 * Bestätigungsdialog – der nie gestartet wurde, die Installation hing also für immer.
 */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val packageName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm == null) {
                    Log.e(TAG, "Session $sessionId ($packageName): Bestätigung verlangt, aber kein EXTRA_INTENT")
                    InstallEvents.publishResult(sessionId, InstallResult.Failure(packageName, status, "Kein Bestätigungsdialog verfügbar"))
                    return
                }
                Log.i(TAG, "Session $sessionId ($packageName): Nutzerbestätigung erforderlich")
                // Gestartet wird der Dialog von der sichtbaren Oberfläche (CatalogScreen) – ein
                // Activity-Start direkt aus einem Receiver im Hintergrund wird ab Android 10
                // blockiert. Ist die App gerade nicht sichtbar, bleibt der Eintrag stehen und der
                // Dialog erscheint beim nächsten Öffnen des Katalogs.
                InstallEvents.publishPendingAction(PendingUserAction(sessionId, packageName, confirm))
            }
            PackageInstaller.STATUS_SUCCESS -> {
                Log.i(TAG, "Session $sessionId ($packageName): Installation erfolgreich")
                InstallEvents.publishResult(sessionId, InstallResult.Success(packageName))
            }
            else -> {
                Log.e(TAG, "Session $sessionId ($packageName): Installation fehlgeschlagen: $status, $message")
                InstallEvents.publishResult(sessionId, InstallResult.Failure(packageName, status, message))
            }
        }
    }

    private companion object {
        const val TAG = "InstallReceiver"
    }
}
