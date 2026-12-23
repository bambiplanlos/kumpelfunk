package de.kumpelfunk.app.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.Group as ChatGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import de.kumpelfunk.core.store.ownTitle
import de.kumpelfunk.core.store.title

/** Satz im Verlauf einer Gruppe. */
fun groupNotice(context: Context, message: StoredMessage, notice: Content.GroupNotice, name: (String) -> String): String {
    val actor = name(message.sender.orEmpty())
    // Beim Umbenennen steht hier der Name der Gruppe.
    val names = notice.names.joinToString(", ") { if (notice.change == Content.GroupChange.RENAMED) it else name(it) }
    fun text(own: Int, other: Int, vararg values: String) =
        if (message.outgoing) context.getString(own, *values) else context.getString(other, actor, *values)
    return when (notice.change) {
        Content.GroupChange.JOINED -> text(R.string.group_created_own, R.string.group_joined)
        Content.GroupChange.RENAMED -> text(R.string.group_renamed_own, R.string.group_renamed, names)
        Content.GroupChange.ADDED -> text(R.string.group_added_own, R.string.group_added, names)
        Content.GroupChange.REMOVED -> text(R.string.group_removed_own, R.string.group_removed, names)
        Content.GroupChange.LEFT -> text(R.string.group_left_own, R.string.group_left)
        Content.GroupChange.ADMIN -> context.getString(R.string.group_admin_now, names)
        Content.GroupChange.TIMER -> timerNotice(context, actor, message.outgoing, notice.seconds)
    }
}

@Composable
private fun PersonRow(contact: Contact, note: String?, modifier: Modifier, end: @Composable () -> Unit = {}) = Row(
    modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 6.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Avatar(contact.username, 40.dp)
    Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(contact.title, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (contact.verified) VerifiedIcon()
        }
        val small = listOfNotNull(contact.ownTitle.takeIf { contact.nickname != null }, note)
        if (small.isNotEmpty()) Text(small.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    end()
}

/** Ohne [group] entsteht eine neue Gruppe, sonst kommen Leute dazu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickMembersScreen(container: AppContainer, group: String?, onBack: () -> Unit, onDone: (String) -> Unit) {
    val existing by remember(group) { container.store.observeGroup(group) }.collectAsStateWithLifecycle(null)
    val contacts by remember { container.store.observeContacts() }.collectAsStateWithLifecycle(null)
    var name by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf(listOf<String>()) }
    val task = viewModel<TaskViewModel>(key = "pick/$group")
    val state by task.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.result) {
        state.result?.let {
            task.reset()
            onDone(it)
        }
    }
    val inside = existing?.members.orEmpty()
    val free = ChatGroup.MAX_MEMBERS - if (group == null) 1 else inside.size
    Scaffold(topBar = {
        TopAppBar(
            { Text(stringResource(if (group == null) R.string.group_new else R.string.group_add)) }, navigationIcon = { BackButton(onBack) },
        )
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            if (group == null) OutlinedTextField(
                name, { name = it.take(ChatGroup.MAX_NAME) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("groupName"),
                label = { Text(stringResource(R.string.group_name)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
            )
            Text(
                stringResource(R.string.group_everyone_needs), Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val list = contacts?.filter { !it.blocked && it.username !in inside }
            if (list?.isEmpty() == true) Hint(stringResource(R.string.group_no_contacts))
            LazyColumn(Modifier.weight(1f)) {
                items(list.orEmpty(), key = { it.username }) { contact ->
                    val on = contact.username in chosen
                    PersonRow(
                        contact, null,
                        Modifier.toggleable(on, enabled = on || chosen.size < free, role = Role.Checkbox) {
                            chosen = if (it) chosen + contact.username else chosen - contact.username
                        },
                    ) { Checkbox(on, onCheckedChange = null) }
                }
            }
            state.error?.let { Text(stringResource(it), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
            Button(
                {
                    task.start {
                        if (group == null) container.client.createGroup(name, chosen)
                        else { container.client.addMembers(group, chosen); "#$group" }
                    }
                },
                Modifier.fillMaxWidth().padding(16.dp),
                enabled = chosen.isNotEmpty() && !state.busy && (group != null || name.isNotBlank()),
            ) {
                Text(
                    stringResource(if (group == null) R.string.group_create else R.string.group_add_submit) +
                        if (chosen.isEmpty()) "" else " (${chosen.size})",
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupScreen(
    container: AppContainer, id: String, onBack: () -> Unit, onAdd: () -> Unit, onOpen: (String) -> Unit, onVerify: (String) -> Unit,
    onGone: () -> Unit, onWallpaper: () -> Unit,
) {
    val wallpapers by container.wallpapers.chosen.collectAsStateWithLifecycle()
    val group by remember(id) { container.store.observeGroup(id) }.collectAsStateWithLifecycle(null)
    val people by remember(id) { container.store.observeMembers(id) }.collectAsStateWithLifecycle(emptyList())
    val own by produceState("") { value = withContext(Dispatchers.IO) { container.store.username().orEmpty() } }
    val task = viewModel<TaskViewModel>(key = "group/$id")
    val state by task.state.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    var member by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val current = group
    LaunchedEffect(state.result) {
        if (state.result == "gone") {
            task.reset()
            onGone()
        }
    }
    Scaffold(topBar = { TopAppBar({ Text(stringResource(R.string.group_title)) }, navigationIcon = { BackButton(onBack) }) }) { padding ->
        if (current == null) return@Scaffold
        val active = current.status == GroupStatus.ACTIVE
        val admin = active && current.admin == own
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp).fillMaxWidth(), Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                Avatar(current.name, 88.dp, user = null)
                Text(current.name, style = MaterialTheme.typography.titleLarge)
                Text(
                    pluralStringResource(R.plurals.group_people, current.members.size, current.members.size),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            for (contact in people) if (contact.pendingIdentityKey != null) {
                KeyChangeCard(container, contact.username) { onVerify(contact.username) }
            }
            if (active) Group {
                Row(
                    Modifier.fillMaxWidth().toggleable(current.muted, role = Role.Switch) {
                        task.start { container.client.muteGroup(id, it); "" }
                    }.heightIn(min = 56.dp).padding(horizontal = 16.dp),
                    Arrangement.SpaceBetween, Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.group_mute))
                    Switch(current.muted, onCheckedChange = null)
                }
                GroupDivider()
                ActionRow(
                    painterResource(R.drawable.ic_timer), stringResource(R.string.timer_title), timerLabel(context, current.timer),
                    enabled = admin && !state.busy,
                ) { asking = "timer" }
                GroupDivider()
                ActionRow(
                    painterResource(R.drawable.ic_image), stringResource(R.string.chat_background),
                    stringResource(if (current.chat in wallpapers) wallpaperName(container.wallpapers.of(current.chat, wallpapers).background) else R.string.background_common),
                    onClick = onWallpaper,
                )
                if (admin) {
                    GroupDivider()
                    ActionRow(rememberVectorPainter(Icons.Default.Edit), stringResource(R.string.group_rename), enabled = !state.busy) { asking = "rename" }
                }
            }
            Group(stringResource(R.string.group_members)) {
                if (admin && current.members.size < ChatGroup.MAX_MEMBERS) {
                    ActionRow(rememberVectorPainter(Icons.Default.Add), stringResource(R.string.group_add), onClick = onAdd)
                    GroupDivider()
                }
                for (name in current.members) {
                    val contact = people.firstOrNull { it.username == name } ?: Contact(name, name = displayName(name))
                    val notes = listOfNotNull(
                        if (name == own) stringResource(R.string.you) else null,
                        if (name == current.admin) stringResource(R.string.group_admin) else null,
                        if (contact.blocked) stringResource(R.string.group_member_blocked) else null,
                    )
                    PersonRow(
                        contact, notes.joinToString(" · ").ifEmpty { null },
                        Modifier.clickable(enabled = name != own) { member = name }.testTag("member/$name"),
                    )
                }
            }
            Group { HideRow(container, current.chat, current.hidden) }
            Group {
                if (active) ActionRow(
                    rememberVectorPainter(Icons.AutoMirrored.Filled.ExitToApp), stringResource(R.string.group_leave),
                    enabled = !state.busy, danger = true,
                ) { asking = "leave" }
                else ActionRow(
                    rememberVectorPainter(Icons.Default.Delete), stringResource(R.string.group_delete), enabled = !state.busy, danger = true,
                ) { asking = "delete" }
            }
            state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        }
        member?.let { name ->
            AlertDialog(
                onDismissRequest = { member = null }, title = { Text(displayName(name)) },
                text = {
                    Column {
                        TextButton({ member = null; onOpen(name) }) { Text(stringResource(R.string.group_write_to)) }
                        TextButton({ member = null; onVerify(name) }) { Text(stringResource(R.string.contact_verify)) }
                        if (admin) TextButton({ member = null; asking = "remove/$name" }) {
                            Text(stringResource(R.string.group_remove), color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                confirmButton = { TextButton({ member = null }) { Text(stringResource(R.string.cancel)) } },
            )
        }
        val question = asking
        when {
            question == "timer" -> TimerDialog(current.timer, { asking = null }) { seconds ->
                task.start { container.client.setTimer(current.chat, seconds); "" }
            }
            question == "rename" -> RenameDialog(stringResource(R.string.group_rename), current.name, ChatGroup.MAX_NAME, { asking = null }) { task.start { container.client.renameGroup(id, it); "" } }
            question == "leave" -> ConfirmDialog(
                stringResource(R.string.group_leave_question, current.name),
                stringResource(if (admin) R.string.group_leave_admin else R.string.group_leave_explain), R.string.group_leave_confirm,
                { asking = null },
            ) { task.start { container.client.leaveGroup(id); "" } }
            question == "delete" -> ConfirmDialog(
                stringResource(R.string.group_delete_question, current.name), stringResource(R.string.delete_chat_explain), R.string.delete,
                { asking = null },
            ) { task.start { container.deleteChat(current.chat); "gone" } }
            question?.startsWith("remove/") == true -> question.removePrefix("remove/").let { name ->
                ConfirmDialog(
                    stringResource(R.string.group_remove_question, displayName(name)), stringResource(R.string.group_remove_explain),
                    R.string.group_remove_confirm, { asking = null },
                ) { task.start { container.client.removeMember(id, name); "" } }
            }
        }
    }
}

@Composable
fun RenameDialog(
    title: String, current: String, max: Int, onDismiss: () -> Unit, hint: String? = null, onRename: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            OutlinedTextField(
                name, { name = it.take(max) }, Modifier.testTag("rename"), singleLine = true,
                supportingText = hint?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
            )
        },
        confirmButton = {
            TextButton({ onDismiss(); onRename(name) }, enabled = hint != null || name.isNotBlank()) {
                Text(stringResource(if (hint == null) R.string.group_rename_confirm else R.string.save))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Steht statt der Eingabe, solange man nicht zugesagt hat. */
@Composable
fun InvitationBar(container: AppContainer, group: ChatGroup) {
    val task = viewModel<TaskViewModel>(key = "invitation/${group.id}")
    val state by task.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.group_invitation, displayName(group.admin), group.name))
        Text(
            stringResource(R.string.group_invitation_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.align(Alignment.End), Arrangement.spacedBy(8.dp)) {
            TextButton({ task.start { container.declineGroup(group.id); "" } }, enabled = !state.busy) {
                Text(stringResource(R.string.group_decline))
            }
            Button({ task.start { container.client.acceptGroup(group.id); "" } }, enabled = !state.busy) {
                Text(stringResource(R.string.group_accept))
            }
        }
    }
}

/** Bei wem eine eigene Gruppennachricht schon angekommen ist. */
@Composable
fun DeliveryDialog(container: AppContainer, message: StoredMessage, onDismiss: () -> Unit) {
    val deliveries by produceState(emptyList(), message) {
        value = withContext(Dispatchers.IO) { container.store.deliveries(message.chat, message.id).sortedBy { it.member } }
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(R.string.delivery_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                for ((label, states) in listOf(
                    R.string.delivery_done to setOf(MessageState.DELIVERED),
                    R.string.delivery_open to setOf(MessageState.WAITING, MessageState.SENT),
                    R.string.delivery_key to setOf(MessageState.BLOCKED_KEY_CHANGE),
                    R.string.delivery_failed to setOf(MessageState.NOT_DELIVERED),
                )) {
                    val lookup = nameLookup()
                    val names = deliveries.filter { it.state in states }.map { lookup(it.member) }
                    if (names.isNotEmpty()) Column {
                        Text(stringResource(label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(names.joinToString(", "))
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
