package de.kumpelfunk.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.glows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.filled.Edit
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MAX_NICKNAME
import de.kumpelfunk.core.store.ownTitle
import de.kumpelfunk.core.store.title

const val CONTACT_MAIL = "kontakt.kumpelfunk@gmail.com"

/**
 * Nur Name und Kennungen, denn gleiche Namen gibt es öfter. Was passiert ist, schreibt man selbst dazu, Nachrichten gehen nie
 * automatisch mit. [moment] ist die Zeit eines gemeldeten Moments. Dessen Inhalt geht ebenfalls nicht mit.
 */
fun reportUri(name: String, username: String, own: String, moment: String? = null, clip: Boolean = false): Uri = Uri.parse(
    "mailto:$CONTACT_MAIL?subject=" + Uri.encode(if (moment == null) "Kumpelfunk: Kontakt melden" else if (clip) "Kumpelfunk: Clip melden" else "Kumpelfunk: Moment melden") + "&body=" +
        Uri.encode(
            (if (moment == null) "Ich möchte den Kontakt „$name“ melden." else "Ich möchte einen ${if (clip) "Clip" else "Moment"} von „$name“ melden, geteilt $moment.") +
                "\nKennung: $username\nMeine Kennung: $own\n\n" + (if (moment == null) "Was ist passiert?" else "Was war zu sehen?") + "\n\n",
        ),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactScreen(container: AppContainer, username: String, onBack: () -> Unit, onVerify: () -> Unit, onWallpaper: () -> Unit) {
    val wallpapers by container.wallpapers.chosen.collectAsStateWithLifecycle()
    val contact by remember(username) { container.store.observeContact(username) }.collectAsStateWithLifecycle(null)
    val own by produceState("") { value = withContext(Dispatchers.IO) { container.store.username().orEmpty() } }
    val task = viewModel<TaskViewModel>(key = "contact/$username")
    val state by task.state.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    var noMail by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val blocked = contact?.blocked == true
    val title = contact?.title ?: username
    val ownTitle = contact?.ownTitle ?: username

    val glows = LocalStyle.current.glows
    Scaffold(
        topBar = { PageBar(stringResource(R.string.contact_title), onBack) },
        containerColor = if (LocalBackdrop.current) Color.Transparent else MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (glows) {
                // Bis der Kontakt gelesen ist, steht nur sein Platz da, ohne Anrufknöpfe.
                ContactHero(container, contact ?: Contact(username, name = displayName(username), listed = false), loaded = contact != null, onBack)
                ContactStatsCards(container, username)
            } else Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                Avatar(username, 88.dp)
                Text(title, style = MaterialTheme.typography.titleLarge)
                if (contact?.nickname != null) Text(ownTitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    stringResource(if (contact?.verified == true) R.string.verify_done else R.string.verify_open, title),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                InterestWords(contact)
            }
            Group {
                ActionRow(
                    rememberVectorPainter(Icons.Default.Edit), stringResource(R.string.nickname),
                    contact?.nickname ?: stringResource(R.string.nickname_none), enabled = !state.busy && contact != null,
                ) { asking = "nickname" }
                GroupDivider()
                ActionRow(
                    rememberVectorPainter(Icons.Default.CheckCircle), stringResource(R.string.contact_verify),
                    stringResource(R.string.contact_verify_hint), onClick = onVerify,
                )
                GroupDivider()
                ActionRow(
                    painterResource(R.drawable.ic_timer), stringResource(R.string.timer_title), timerLabel(context, contact?.timer),
                    enabled = !state.busy && !blocked,
                ) { asking = "timer" }
                GroupDivider()
                ActionRow(
                    painterResource(R.drawable.ic_image), stringResource(R.string.chat_background),
                    stringResource(if (username in wallpapers) wallpaperName(container.wallpapers.of(username, wallpapers).background) else R.string.background_common),
                    onClick = onWallpaper,
                )
            }
            if (contact != null) Group { MuteMomentsRow(container, username) }
            if (contact != null) Group { HideRow(container, username, contact?.hidden == true) }
            Group {
                ActionRow(
                    painterResource(R.drawable.ic_block), stringResource(if (blocked) R.string.unblock else R.string.block),
                    enabled = !state.busy,
                ) { asking = if (blocked) "unblock" else "block" }
                GroupDivider()
                ActionRow(painterResource(R.drawable.ic_flag), stringResource(R.string.report)) {
                    try {
                        context.startActivity(Intent(Intent.ACTION_SENDTO, reportUri(title, username, own)))
                    } catch (_: ActivityNotFoundException) {
                        noMail = true
                    }
                }
                GroupDivider()
                ActionRow(
                    rememberVectorPainter(Icons.Default.Delete), stringResource(R.string.delete_chat),
                    enabled = !state.busy, danger = true,
                ) { asking = "delete" }
            }
            if (noMail) Text(stringResource(R.string.report_no_mail, CONTACT_MAIL))
            state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        }
    }
    when (asking) {
        "nickname" -> RenameDialog(
            stringResource(R.string.nickname), contact?.nickname.orEmpty(), MAX_NICKNAME, { asking = null },
            stringResource(R.string.nickname_hint, ownTitle),
        ) { task.start { container.client.setNickname(username, it); "" } }
        "timer" -> TimerDialog(contact?.timer, { asking = null }) { seconds ->
            task.start { container.client.setTimer(username, seconds); "" }
        }
        "block" -> ConfirmDialog(stringResource(R.string.block_question, title), stringResource(R.string.block_explain), R.string.block_confirm, { asking = null }) {
            task.start { container.client.setBlocked(username, true); "" }
        }
        "unblock" -> ConfirmDialog(stringResource(R.string.unblock_question, title), stringResource(R.string.unblock_explain), R.string.unblock, { asking = null }) {
            task.start { container.client.setBlocked(username, false); "" }
        }
        "delete" -> ConfirmDialog(stringResource(R.string.delete_chat_question, title), stringResource(R.string.delete_chat_explain), R.string.delete, { asking = null }) {
            task.start { container.deleteChat(username); "" }
        }
    }
}

/** Mit [typedName] muss der Name zur Bestätigung eingetippt werden. */
@Composable
fun ConfirmDialog(
    title: String, text: String, action: Int, onDismiss: () -> Unit, typedName: String? = null, onConfirm: () -> Unit,
) {
    var typed by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text)
                if (typedName != null) {
                    OutlinedTextField(
                        typed, { typed = it }, Modifier.testTag("confirmName"), singleLine = true,
                        label = { Text(stringResource(R.string.register_name)) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                { onDismiss(); onConfirm() }, Modifier.testTag("confirm"),
                enabled = typedName == null || typed.trim().equals(typedName, ignoreCase = true),
            ) { Text(stringResource(action), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
