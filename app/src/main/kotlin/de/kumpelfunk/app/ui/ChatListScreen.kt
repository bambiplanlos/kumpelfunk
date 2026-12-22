package de.kumpelfunk.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.ChatPreview
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.StoredMessage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatListScreen(container: AppContainer, onAdd: () -> Unit, onSettings: () -> Unit, onOpen: (String) -> Unit) {
    val chats by remember { container.store.observeChats() }.collectAsStateWithLifecycle(null)
    Scaffold(topBar = {
        TopAppBar(
            { Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold) },
            actions = {
                IconButton(onAdd) { Icon(Icons.Default.Add, stringResource(R.string.add_title)) }
                IconButton(onSettings) { Icon(Icons.Default.Settings, stringResource(R.string.settings_title)) }
            },
        )
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ConnectionBanner(container)
            PushBlockedCard(container)
            chats?.let { list ->
                if (list.isEmpty()) {
                    EmptyChats()
                } else {
                    LazyColumn { items(list, key = { it.username }) { ChatRow(it) { onOpen(it.username) } } }
                }
            }
        }
    }
}

@Composable
private fun PushBlockedCard(container: AppContainer) {
    val blocked by container.pushBlocked.collectAsStateWithLifecycle()
    if (!blocked) return
    Card(Modifier.fillMaxWidth().padding(12.dp)) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.push_blocked_title), style = MaterialTheme.typography.titleMedium)
            SelectionContainer { Text(stringResource(R.string.push_blocked_text)) }
            TextButton({ container.startPush() }, Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.push_blocked_retry))
            }
        }
    }
}

@Composable
private fun EmptyChats() = Column(
    Modifier.fillMaxSize().padding(32.dp),
    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
) {
    Text(stringResource(R.string.chats_empty_title), style = MaterialTheme.typography.titleLarge)
    Text(
        stringResource(R.string.chats_empty_text), color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun ChatRow(chat: ChatPreview, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Avatar(chat.username)
    Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(chat.username, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (chat.verified) VerifiedIcon()
        }
        Text(
            previewText(chat.last), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    Column(horizontalAlignment = Alignment.End) {
        chat.last?.let { Text(timeText(it.timestamp), style = MaterialTheme.typography.labelSmall) }
        if (chat.unread > 0) {
            Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
                Text("${chat.unread}")
            }
        }
    }
}

@Composable
fun VerifiedIcon() {
    Spacer(Modifier.width(4.dp))
    Icon(
        Icons.Default.CheckCircle, stringResource(R.string.verified), Modifier.size(16.dp),
        tint = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun previewText(message: StoredMessage?): String = when (val content = message?.content) {
    is Content.Text -> content.text
    is Content.Image -> stringResource(R.string.chats_photo)
    is Content.Voice -> stringResource(R.string.chats_voice)
    is Content.Timer -> timerNotice(LocalContext.current, message.chat, message.outgoing, content.seconds)
    Content.Unknown -> stringResource(R.string.message_unknown)
    null -> stringResource(if (message == null) R.string.chats_no_messages else R.string.message_undecryptable)
}
