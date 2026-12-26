package de.kumpelfunk.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Für alles, was Nachrichtentext zeigt. Anders als collectAsStateWithLifecycle vergisst es den Wert, sobald die
 * Seite nicht mehr zu sehen ist: Was inzwischen gelöscht oder versteckt wurde, blitzte sonst bei der Rückkehr kurz
 * auf. null heißt, es ist noch nichts Frisches gelesen.
 */
@Composable
fun <T> Flow<T>.collectWhileVisible(state: MutableState<T?> = remember(this) { mutableStateOf(null) }): State<T?> {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Ein Effekt für beides: Leeren hängt so nicht davon ab, wie weit das Lesen gekommen ist.
    LifecycleStartEffect(this, state) {
        val reading = scope.launch { collect { state.value = it } }
        onStopOrDispose {
            reading.cancel()
            // Nicht beim bloßen Wechsel des Flows, etwa beim Weitertippen in der Suche.
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) state.value = null
        }
    }
    return state
}
