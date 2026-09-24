package de.ble1st.appstore.data

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update

/** Endgültiges Ergebnis einer PackageInstaller-Session. */
sealed class InstallResult {
    abstract val packageName: String?

    data class Success(override val packageName: String?) : InstallResult()
    data class Failure(override val packageName: String?, val status: Int, val message: String?) : InstallResult()
}

/** Das System verlangt eine Bestätigung durch den Nutzer; [confirmIntent] muss gestartet werden. */
data class PendingUserAction(val sessionId: Int, val packageName: String?, val confirmIntent: Intent)

/**
 * Prozessweite Brücke zwischen [InstallReceiver] (bekommt die Session-Ergebnisse vom System) und
 * der Oberfläche. Bewusst als StateFlow-Maps statt eines SharedFlow ohne Puffer: Das Ergebnis
 * kann eintreffen, bevor das ViewModel nach `commit()` zu warten beginnt – ein nicht gepufferter
 * Event ginge dann verloren und die Installation hinge in der UI für immer.
 */
object InstallEvents {
    private val _results = MutableStateFlow<Map<Int, InstallResult>>(emptyMap())
    private val _pendingActions = MutableStateFlow<List<PendingUserAction>>(emptyList())

    /** Noch nicht von der UI gestartete Bestätigungsdialoge. */
    val pendingActions: StateFlow<List<PendingUserAction>> = _pendingActions.asStateFlow()

    fun publishResult(sessionId: Int, result: InstallResult) {
        _results.update { it + (sessionId to result) }
    }

    fun publishPendingAction(action: PendingUserAction) {
        _pendingActions.update { current -> current.filterNot { it.sessionId == action.sessionId } + action }
    }

    /** Die UI hat den Dialog gestartet (oder verworfen) – nicht erneut anbieten. */
    fun consumePendingAction(sessionId: Int) {
        _pendingActions.update { current -> current.filterNot { it.sessionId == sessionId } }
    }

    /** Wartet auf das endgültige Ergebnis der Session und entfernt es danach aus dem Speicher. */
    suspend fun awaitResult(sessionId: Int): InstallResult {
        val result = _results.mapNotNull { it[sessionId] }.first()
        _results.update { it - sessionId }
        return result
    }
}
