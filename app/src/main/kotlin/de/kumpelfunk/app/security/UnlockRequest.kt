package de.kumpelfunk.app.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Die Entsperrabfrage auf Android 10, dort eine eigene Seite des Systems. Schließt sie sich, kehrt die App zurück, ohne
 * dass jemand fort war. Von selbst gefragt wird deshalb nur einmal je Start. [now] ist die Gerätelaufzeit in Millisekunden.
 */
class UnlockRequest(private val now: () -> Long, askedAt: Long? = null) {
    /** Wann die noch offene Abfrage gestellt wurde. Muss einen Neuaufbau der Oberfläche überleben. */
    var askedAt: Long? = askedAt
        private set
    private var due = false
    private val late = MutableStateFlow(false)
    /** Ob die letzte Bestätigung zu spät kam. */
    val tooLate: StateFlow<Boolean> = late.asStateFlow()

    fun onStart() { due = true }

    /** Ob jetzt gefragt werden soll. Die Taste geht auch bei offener Abfrage, damit niemand ausgesperrt bleibt. */
    fun ask(automatic: Boolean): Boolean {
        if (automatic && (askedAt != null || !due)) return false
        if (openFor(DOUBLE_TAP_MILLIS)) return false
        due = false
        late.value = false
        askedAt = now()
        return true
    }

    /**
     * Ob die Antwort entsperrt. Das System reicht sie erst bei der Rückkehr weiter und sagt nicht, wann bestätigt wurde.
     * Deshalb gilt ab der Frage dieselbe Frist wie für die Sperre. Danach fragt erst die Taste wieder, sonst läge das
     * Fenster des Systems über dem Hinweis.
     */
    fun answered(confirmed: Boolean): Boolean {
        val valid = openFor(AppLock.TIMEOUT_MILLIS)
        if (confirmed && !valid && askedAt != null) {
            late.value = true
            due = false
        }
        askedAt = null
        return confirmed && valid
    }

    private fun openFor(millis: Long) = askedAt?.let { now() - it in 0 until millis } ?: false

    private companion object { const val DOUBLE_TAP_MILLIS = 1_000L }
}
