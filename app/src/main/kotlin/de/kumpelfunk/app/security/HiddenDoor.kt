package de.kumpelfunk.app.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Ob die versteckten Chats gerade offen sind. Sie schließen, sobald man die App verlässt. [now] ist die Gerätelaufzeit. */
class HiddenDoor(private val now: () -> Long) {
    private val state = MutableStateFlow(false)
    val open: StateFlow<Boolean> = state.asStateFlow()
    private var allowed: Long? = null
    private var leftAt: Long? = null

    fun open() { state.value = true }

    fun close() {
        state.value = false
        allowed = null
        leftAt = null
    }

    /** Gleich öffnet sich eine fremde Auswahl, etwa für ein Bild. Deren Ergebnis soll noch ankommen. */
    fun onPick(millis: Long = PICK_MILLIS) { allowed = millis }
    fun onPicked() { allowed = null }

    fun onLeave() { if (allowed != null) leftAt = now() else close() }

    fun onReturn() {
        leftAt?.let { if (now() - it >= (allowed ?: PICK_MILLIS)) close() }
        leftAt = null
    }

    companion object {
        private const val PICK_MILLIS = 60_000L

        /** Zwei Minuten Film, dazu Ausrichten und Ansehen. */
        const val RECORD_MILLIS = 5 * 60_000L
    }
}
