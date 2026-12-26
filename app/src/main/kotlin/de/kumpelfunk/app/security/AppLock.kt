package de.kumpelfunk.app.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Ob statt der App nur „Entsperren“ zu sehen ist. Ohne Bildschirmsperre auf dem Gerät gibt es nichts, womit man sich ausweisen könnte. */
fun isShut(locked: Boolean, enabled: Boolean, deviceSecure: Boolean): Boolean = locked && enabled && deviceSecure

/** Gesperrt ab Start und nach einer Minute im Hintergrund. [now] ist die Gerätelaufzeit in Millisekunden. */
class AppLock(private val now: () -> Long) {
    private val state = MutableStateFlow(true)
    val locked: StateFlow<Boolean> = state.asStateFlow()
    private var leftAt: Long? = null

    fun onBackground() { leftAt = now() }

    fun onForeground() {
        leftAt?.let { if (now() - it >= TIMEOUT_MILLIS) state.value = true }
        leftAt = null
    }

    fun onUnlocked() { state.value = false }

    companion object { const val TIMEOUT_MILLIS = 60_000L }
}
