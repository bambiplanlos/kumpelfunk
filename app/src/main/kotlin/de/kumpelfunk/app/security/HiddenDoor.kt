package de.kumpelfunk.app.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Ob die versteckten Chats gerade offen sind. Sie schließen, sobald man die App verlässt. [now] ist die Gerätelaufzeit. */
class HiddenDoor(private val now: () -> Long) {
    private val state = MutableStateFlow(false)
    val open: StateFlow<Boolean> = state.asStateFlow()
    private var picking = false
    private var leftAt: Long? = null

    fun open() { state.value = true }

    fun close() {
        state.value = false
        picking = false
        leftAt = null
    }

    /** Gleich öffnet sich eine fremde Auswahl, etwa für ein Bild. Deren Ergebnis soll noch ankommen. */
    fun onPick() { picking = true }
    fun onPicked() { picking = false }

    fun onLeave() { if (picking) leftAt = now() else close() }

    fun onReturn() {
        leftAt?.let { if (now() - it >= PICK_MILLIS) close() }
        leftAt = null
    }

    private companion object { const val PICK_MILLIS = 60_000L }
}
