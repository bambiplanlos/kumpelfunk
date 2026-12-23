package de.kumpelfunk.app.ui

import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.client.InviteLimitException
import de.kumpelfunk.core.crypto.ContactCode
import de.kumpelfunk.core.net.ApiRejected
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LIMIT = "limit:"
private const val OLD_SERVER = "old"

/** Ergebnis als Text: Code und Ablauf, [LIMIT] mit Zeitpunkt oder [OLD_SERVER]. */
private suspend fun invitation(container: AppContainer, fresh: Boolean): String = try {
    val invitation = container.client.invitation(fresh)
    val store = container.store
    val code = ContactCode.encodeInvitation(
        store.username()!!, store.identityKeyPair.publicKey.serialize(), store.displayName()!!, invitation.code, invitation.secret,
    )
    code + "|" + invitation.expiresAt
} catch (e: InviteLimitException) {
    LIMIT + e.until
} catch (e: ApiRejected) {
    if (e.status == 404) OLD_SERVER else throw e
}

/** Ein Code für Konto und Kontakt. Wird er benutzt, solange er zu sehen ist, geht es gleich in den Chat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InviteScreen(container: AppContainer, onBack: () -> Unit, onJoined: (String) -> Unit) {
    val task = viewModel<TaskViewModel>(key = "invitation")
    val state by task.state.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var until by remember { mutableStateOf<Long?>(null) }
    var old by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun load(fresh: Boolean) {
        until = null
        old = false
        task.start { invitation(container, fresh) }
    }
    LaunchedEffect(Unit) {
        task.reset()
        load(false)
    }
    LaunchedEffect(Unit) { container.client.joined.collect(onJoined) }
    LifecycleResumeEffect(Unit) {
        container.showsInvitation = true
        onPauseOrDispose { container.showsInvitation = false }
    }
    LaunchedEffect(state.result) {
        val result = state.result ?: return@LaunchedEffect
        when {
            result == OLD_SERVER -> old = true
            result.startsWith(LIMIT) -> until = result.removePrefix(LIMIT).toLong()
            else -> shown = result.substringBeforeLast("|") to result.substringAfterLast("|").toLong()
        }
        task.reset()
    }
    fun date(time: Long) = DateUtils.formatDateTime(
        context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_TIME,
    )

    Scaffold(topBar = {
        TopAppBar({ Text(stringResource(R.string.invite_title)) }, navigationIcon = { BackButton(onBack) })
    }) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.invite_hint))
            val problem = until?.let { stringResource(R.string.invite_limit, date(it)) }
                ?: if (old) stringResource(R.string.invite_old_server) else state.error?.let { stringResource(it) }
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val current = shown
            if (current == null) {
                if (state.busy) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                else if (problem != null) Button({ load(false) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.invite_retry)) }
                return@Column
            }
            val (code, expires) = current
            val bitmap = remember(code) { qrBitmap(code) }
            Image(
                bitmap.asImageBitmap(), stringResource(R.string.invite_code), Modifier.size(280.dp).align(Alignment.CenterHorizontally),
                filterQuality = FilterQuality.None,
            )
            Text(stringResource(R.string.invite_valid, date(expires)))
            Button(
                { scope.launch { withContext(Dispatchers.IO) { shareCode(context, code, "Kumpelfunk-Einladung.png") } } }, Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.invite_share)) }
            OutlinedButton({ load(true) }, Modifier.fillMaxWidth(), enabled = !state.busy) { Text(stringResource(R.string.invite_next)) }
            Text(
                stringResource(R.string.invite_share_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Einladung beim Anlegen eines Kontos: [card] ist der gescannte Code, [typed] ein abgetippter. */
@Composable
fun InvitationInput(card: String, onCard: (String) -> Unit, typed: String, onTyped: (String) -> Unit, enabled: Boolean) {
    var error by remember { mutableStateOf<Int?>(null) }
    val reader = codeReader({ error = it }) { text ->
        val code = ContactCode.decode(text)
        when {
            code == null -> error = R.string.scan_not_kumpelfunk
            code.invite == null -> error = R.string.invite_not_invitation
            else -> onCard(text)
        }
    }
    val inviter = remember(card) { ContactCode.decode(card) }
    if (inviter != null) {
        Text(stringResource(R.string.invite_from, inviter.name ?: inviter.username), style = MaterialTheme.typography.titleMedium)
        TextButton({ onCard("") }, enabled = enabled) { Text(stringResource(R.string.invite_other)) }
        return
    }
    Button(reader.scan, Modifier.fillMaxWidth(), enabled = enabled) { Text(stringResource(R.string.invite_scan)) }
    OutlinedButton(reader.pick, Modifier.fillMaxWidth(), enabled = enabled) { Text(stringResource(R.string.invite_picture)) }
    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    OutlinedTextField(
        typed, onTyped, Modifier.fillMaxWidth().testTag("invite"),
        label = { Text(stringResource(R.string.register_invite)) }, singleLine = true, keyboardOptions = plainInput,
    )
}

suspend fun signUp(container: AppContainer, card: String, typed: String, name: String) {
    val code = ContactCode.decode(card)
    if (code != null) container.client.signUp(code, name) else container.client.signUp(typed, name)
}
