package de.kumpelfunk.app.ui

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.security.AppLock
import de.kumpelfunk.app.security.isShut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import androidx.compose.runtime.collectAsState

/**
 * Zeigt die App erst nach dem Entsperren. Ohne Bildschirmsperre auf dem Gerät gibt es nichts,
 * womit man sich ausweisen könnte, dann bleibt die App offen statt jemanden auszusperren.
 */
@Composable
fun AppGate(
    container: AppContainer,
    lock: AppLock,
    deviceSecure: Boolean,
    openChat: MutableState<String?> = remember { mutableStateOf(null) },
    tooLate: Boolean = false,
    shared: MutableStateFlow<String?> = remember { MutableStateFlow(null) },
    authenticate: (automatic: Boolean) -> Unit,
) {
    val locked by lock.locked.collectAsStateWithLifecycle()
    val enabled by container.settings.lockEnabled.collectAsStateWithLifecycle()
    val screenshots by container.settings.allowScreenshots.collectAsStateWithLifecycle()
    // Offenes Verstecktes soll auch nicht in der App-Übersicht zu sehen sein.
    val hiddenOpen by container.door.open.collectAsState()
    SecureWindow(!screenshots || hiddenOpen)
    // Empfangen wird auch, solange die Oberfläche gesperrt ist.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { container.connect() }
    }

    val states = rememberSaveableStateHolder()
    Column {
        CallBanner(container)
        if (isShut(locked, enabled, deviceSecure)) {
            // Gleich nach dem Entsperren steht diese Seite noch einen Moment da.
            LockScreen(tooLate) { automatic -> if (lock.locked.value) authenticate(automatic) }
        } else {
            // Beim Sperren gehen weder der offene Chat noch ein Entwurf verloren.
            states.SaveableStateProvider("app") { KumpelfunkRoot(container, deviceSecure, openChat, shared) }
        }
    }
}

@Composable
private fun SecureWindow(secure: Boolean) {
    val window = LocalActivity.current?.window ?: return
    SideEffect {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        if (secure) window.addFlags(flag) else window.clearFlags(flag)
    }
}

@Composable
private fun LockScreen(tooLate: Boolean, onUnlock: (automatic: Boolean) -> Unit) {
    LifecycleResumeEffect(Unit) {
        onUnlock(true)
        onPauseOrDispose { }
    }
    Column(
        Modifier.fillMaxSize(), Arrangement.spacedBy(24.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.Lock, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.lock_title), style = MaterialTheme.typography.titleLarge)
        if (tooLate) Text(stringResource(R.string.lock_too_late), Modifier.padding(horizontal = 24.dp), textAlign = TextAlign.Center)
        Button({ onUnlock(false) }) { Text(stringResource(R.string.lock_unlock)) }
    }
}
