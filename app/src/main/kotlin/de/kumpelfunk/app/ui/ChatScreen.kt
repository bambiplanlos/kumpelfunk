package de.kumpelfunk.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.audio.RecorderViewModel
import de.kumpelfunk.app.audio.VoicePlayer
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.images.ImagePreparer
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Locale

private const val MAX_TEXT = 10_000

private fun listKey(message: StoredMessage) = "${message.outgoing}${message.id}"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(container: AppContainer, username: String, onBack: () -> Unit, onVerify: () -> Unit, onContact: () -> Unit) {
    val messages by remember(username) { container.store.observeMessages(username) }
        .collectAsStateWithLifecycle(emptyList())
    val contact by remember(username) { container.store.observeContact(username) }.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()

    val imageTask = viewModel<TaskViewModel>(key = "image/$username")
    val imageState by imageTask.state.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.applicationContext.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) imageTask.start {
            val image = ImagePreparer(resolver).prepare(uri)
            container.client.sendImage(username, image.jpeg, image.width, image.height)
        }
    }

    val recorder = recorderFor(username)
    val recording by recorder.state.collectAsStateWithLifecycle()
    val player = viewModel<VoicePlayer>()

    var visible by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        visible = true
        container.visibleChat = username
        onPauseOrDispose {
            visible = false
            container.visibleChat = null
            recorder.stop()
            player.pause()
        }
    }
    LaunchedEffect(visible, messages) {
        if (visible && messages.any { !it.read }) withContext(Dispatchers.IO) { container.markRead(username) }
    }

    // Die Liste hält sonst die alte Nachricht fest, und neue blieben unsichtbar unter dem Rand.
    // Wer weiter oben liest, wird nur durch eigene Nachrichten nach unten geholt.
    val list = rememberLazyListState()
    val newest = messages.lastOrNull()
    val shown = remember { arrayOfNulls<String>(1) }
    SideEffect {
        val key = newest?.let(::listKey)
        // Ist die bisher letzte Nachricht gelöscht, kam nichts Neues dazu.
        if (key != null && key != shown[0] && (shown[0] == null || messages.any { listKey(it) == shown[0] })) {
            // Nicht nach der Position fragen: Die Liste kann schon verschoben sein, bevor das hier läuft.
            val wasAtBottom = shown[0] == null || list.layoutInfo.visibleItemsInfo.any { it.key == shown[0] }
            if (newest.outgoing || wasAtBottom) list.requestScrollToItem(0)
        }
        shown[0] = key
    }

    Scaffold(topBar = {
        TopAppBar(
            title = {
                Row(Modifier.clickable(onClick = onContact), verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text(username)
                        contact?.timer?.let {
                            Text(
                                stringResource(R.string.timer_active, timerLabel(LocalContext.current, it)),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    if (contact?.verified == true) VerifiedIcon()
                }
            },
            navigationIcon = { BackButton(onBack) },
        )
    }) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()) {
            ConnectionBanner(container)
            if (contact?.pendingIdentityKey != null) KeyChangeCard(container, username, onVerify)
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp).testTag("messages"),
                state = list,
                reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
            ) {
                items(messages.asReversed(), key = ::listKey) {
                    val content = it.content
                    if (content is Content.Timer) TimerNotice(container, it, content) else MessageBubble(container, player, it)
                }
            }
            if (contact?.blocked == true) {
                BlockedBar(container, username)
                return@Column
            }
            imageState.error?.let {
                Text(stringResource(it), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
            }
            (recording as? RecorderViewModel.State.Idle)?.error?.let {
                Text(stringResource(it), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
            }
            if (recording !is RecorderViewModel.State.Idle) {
                RecordingBar(recorder, recording) {
                    recorder.send { container.client.sendVoice(username, it.audio, it.durationMillis) }
                }
                return@Column
            }
            val pick = {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            MessageInput(recorder, onPickImage = pick, imageBusy = imageState.busy, onSend = { text ->
                scope.launch(Dispatchers.IO + NonCancellable) { container.client.sendText(username, text) }
            })
        }
    }
}

@Composable
private fun BlockedBar(container: AppContainer, username: String) {
    val task = viewModel<TaskViewModel>(key = "unblock/$username")
    val state by task.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.blocked_info, username))
        state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        TextButton({ task.start { container.client.setBlocked(username, false); "" } }, enabled = !state.busy) {
            Text(stringResource(R.string.unblock))
        }
    }
}

@Composable
private fun MessageInput(recorder: RecorderViewModel, onPickImage: () -> Unit, imageBusy: Boolean, onSend: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val tooLong = text.length > MAX_TEXT
    Column(Modifier.fillMaxWidth().padding(8.dp)) {
        if (tooLong) {
            val format = NumberFormat.getIntegerInstance(Locale.GERMANY)
            Text(
                stringResource(R.string.message_too_long, format.format(text.length), format.format(MAX_TEXT)),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onPickImage, enabled = !imageBusy) {
                Icon(Icons.Default.Add, stringResource(R.string.image_send))
            }
            OutlinedTextField(
                text, { text = it }, Modifier.weight(1f).testTag("message"),
                placeholder = { Text(stringResource(R.string.message_hint)) },
                maxLines = 5, isError = tooLong, shape = RoundedCornerShape(24.dp),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
            )
            Spacer(Modifier.width(8.dp))
            if (text.isEmpty()) MicrophoneButton(recorder)
            else FilledIconButton({ onSend(text); text = "" }, enabled = text.isNotBlank() && !tooLong) {
                Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.message_send))
            }
        }
    }
}

@Composable
private fun MessageBubble(container: AppContainer, player: VoicePlayer, message: StoredMessage) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    Box(
        Modifier.fillMaxWidth(),
        contentAlignment = if (message.outgoing) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Column(
            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp))
                .background(if (message.outgoing) colors.primaryContainer else colors.surfaceVariant)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            MessageContent(container, player, message)
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(timeText(message.timestamp), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                StateSign(message.state, onResend = {
                    scope.launch(Dispatchers.IO + NonCancellable) { container.client.resend(message.id) }
                })
            }
        }
    }
}

@Composable
private fun TimerNotice(container: AppContainer, message: StoredMessage, content: Content.Timer) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            timerNotice(LocalContext.current, message.chat, message.outgoing, content.seconds),
            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StateSign(message.state, onResend = {
            scope.launch(Dispatchers.IO + NonCancellable) { container.client.resend(message.id) }
        })
    }
}

@Composable
private fun MessageContent(container: AppContainer, player: VoicePlayer, message: StoredMessage) {
    when (val content = message.content) {
        is Content.Text -> SelectionContainer { Text(content.text) }
        is Content.Image -> ChatImage(container, message, content)
        is Content.Voice -> VoiceMessage(container, player, message, content)
        // Steht als Hinweis ohne Sprechblase im Chat.
        is Content.Timer -> Unit
        Content.Unknown -> Text(stringResource(R.string.message_unknown), fontStyle = FontStyle.Italic)
        null -> Text(stringResource(R.string.message_undecryptable), fontStyle = FontStyle.Italic)
    }
}

@Composable
private fun StateSign(state: MessageState, onResend: () -> Unit) {
    val style = MaterialTheme.typography.labelSmall
    val error = MaterialTheme.colorScheme.error
    when (state) {
        MessageState.WAITING -> Sign("🕓", stringResource(R.string.state_waiting))
        MessageState.SENT -> Sign("✓", stringResource(R.string.state_sent))
        MessageState.DELIVERED -> Sign("✓✓", stringResource(R.string.state_delivered))
        MessageState.NOT_DELIVERED -> Text(
            stringResource(R.string.state_not_delivered), Modifier.clickable(onClick = onResend), color = error, style = style,
        )
        MessageState.BLOCKED_KEY_CHANGE -> Text(stringResource(R.string.state_blocked), color = error, style = style)
        MessageState.RECEIVED, MessageState.UNDECRYPTABLE -> Unit
    }
}

@Composable
private fun Sign(sign: String, description: String) = Text(
    sign, Modifier.semantics { contentDescription = description }, style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.primary,
)
