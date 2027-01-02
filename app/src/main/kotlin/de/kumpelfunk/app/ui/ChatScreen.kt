package de.kumpelfunk.app.ui

import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import de.kumpelfunk.app.data.Sticker
import de.kumpelfunk.app.data.TapGuard
import de.kumpelfunk.app.data.stickerOf
import kotlinx.coroutines.flow.drop
import de.kumpelfunk.core.polls.pollViews
import de.kumpelfunk.core.polls.PollView
import de.kumpelfunk.core.call.CallState
import de.kumpelfunk.app.data.glows
import androidx.compose.runtime.MutableState
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.activity.compose.LocalActivity
import de.kumpelfunk.app.data.AppStyle
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import de.kumpelfunk.app.call.CallActivity
import de.kumpelfunk.app.call.CallNetwork
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.audio.RecorderViewModel
import de.kumpelfunk.app.audio.VoicePlayer
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.TextSize
import de.kumpelfunk.core.client.KeyStanding
import de.kumpelfunk.core.client.keyStanding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalConfiguration
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.Reactions
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.currentReactions
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import de.kumpelfunk.app.security.HiddenDoor
import de.kumpelfunk.app.video.RecordVideo
import de.kumpelfunk.app.video.VideoPreparer
import de.kumpelfunk.app.video.VideoSender
import de.kumpelfunk.core.store.ownTitle
import de.kumpelfunk.core.meetings.MeetingView
import de.kumpelfunk.core.meetings.meetingViews

internal const val MAX_TEXT = 10_000
private const val FOLLOW_MILLIS = 5 * 60_000L

private fun listKey(message: StoredMessage) = "${message.outgoing}${message.id}"

@Composable
fun ChatScreen(container: AppContainer, username: String, onBack: () -> Unit, onVerify: () -> Unit, onContact: () -> Unit, onMeeting: (id: String?) -> Unit = {}, onPoll: () -> Unit = {},
    /** Text aus einer anderen App. Er kommt ins Eingabefeld, gesendet wird er nicht. */
    shared: String? = null, onShared: () -> Unit = {},
) {
    // Aus der Gruppe zur Prüfseite eines Mitglieds und zurück in die Gruppe. Der Entwurf bleibt dabei stehen.
    var checking by rememberSaveable { mutableStateOf<String?>(null) }
    val states = rememberSaveableStateHolder()
    val member = checking
    // Hier oben, denn auch ein Foto von der Seite davor kann die Antwort sein.
    val reply = rememberSaveable { mutableStateOf<String?>(null) }
    val photos = viewModel<PhotoSender>(key = "photo/$username")
    val photo by photos.draft.collectAsStateWithLifecycle()
    val draft = photo
    if (member != null) {
        BackHandler { checking = null }
        VerifyScreen(container, member, onBack = { checking = null })
    } else if (draft != null) WithBackdrop(container, visible = false, glow = LocalStyle.current.glows) {
        PhotoPage(draft, photos::setOnce, onBack = photos::close) {
            val target = reply.value
            photos.send { image, once ->
                if (once) container.client.sendOncePhoto(username, image.jpeg, image.width, image.height, target)
                else container.client.sendImage(username, image.jpeg, image.width, image.height, target)
                if (reply.value == target) reply.value = null
            }
        }
    } else states.SaveableStateProvider("chat") {
        ChatContent(container, username, onBack, onVerify, onContact, onMeeting, onPoll, reply, photos, shared, onShared, onVerifyMember = { checking = it })
    }
}

/** Ob der Schlüssel in einer gemeinsamen Gruppe nicht passt. Versteckte Gruppen zählen nur, solange sie offen sind. */
@Composable
private fun mismatchInGroup(container: AppContainer, username: String): Boolean {
    val open by container.door.open.collectAsState()
    val found by remember(username, open) {
        container.store.observeContact(username).map { contact ->
            contact != null && container.store.groups().any {
                it.status == GroupStatus.ACTIVE && (open || !it.hidden) && username in it.members &&
                    keyStanding(it, contact) == KeyStanding.MISMATCH
            }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }.collectAsStateWithLifecycle(false)
    return found
}

/** Was klein unter dem Namen steht. Quer teilen sich die Angaben eine Zeile, sonst bliebe unter dem Kopf kaum Platz für den Chat. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeaderLines(content: @Composable () -> Unit) {
    if (LocalConfiguration.current.screenHeightDp < 480) FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    else Column { content() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatContent(
    container: AppContainer, username: String, onBack: () -> Unit, onVerify: () -> Unit, onContact: () -> Unit, onMeeting: (id: String?) -> Unit,
    onPoll: () -> Unit, reply: MutableState<String?>, photos: PhotoSender, shared: String?, onShared: () -> Unit, onVerifyMember: (String) -> Unit,
) {
    /** null, solange noch nichts gelesen ist, auch kurz nach der Rückkehr zur App. */
    val loaded by remember(username) { container.store.observeMessages(username) }.collectWhileVisible()
    val messages = loaded.orEmpty()
    val recentStickers by remember { container.store.observeRecentStickers() }.collectWhileVisible()
    val groupId = Group.idOf(username)
    val group by remember(username) { container.store.observeGroup(groupId) }.collectAsStateWithLifecycle(null)
    // Abgelehnt oder gelöscht, auch wenn man über eine alte Benachrichtigung hierher kommt.
    if (groupId != null) LaunchedEffect(groupId) {
        container.store.observeGroup(groupId).first { it == null }
        onBack()
    }
    val members by remember(username) { container.store.observeMembers(groupId) }.collectAsStateWithLifecycle(emptyList())
    val title = if (groupId == null) displayName(username) else group?.name.orEmpty()
    val reactionRows by remember(username) { container.store.observeReactions(username) }
        .collectAsStateWithLifecycle(emptyList())
    val reactions = remember(reactionRows) { currentReactions(reactionRows) }
    // Was jemand geantwortet hat, zählt nur für die, die jetzt dazugehören.
    val meetings = remember(messages, reactionRows, group) {
        if (groupId != null && group == null) emptyMap() else meetingViews(messages, reactionRows, group?.members?.toSet()).associateBy { it.message.id }
    }
    val polls = remember(messages, reactionRows, group, members) {
        if (groupId != null && group == null) emptyMap()
        else pollViews(messages, reactionRows, group?.members?.toSet(), members.filter { it.blocked }.map { it.username }.toSet()).associateBy { it.message.id }
    }
    val byId = remember(messages) { messages.associateBy { it.id } }
    var replyTo by reply
    /** Erst nach dem Senden, damit die Antwort nach einem Fehler nicht verloren ist. */
    fun replied(id: String?) { if (replyTo == id) replyTo = null }
    LaunchedEffect(loaded) { if (loaded != null && (replyTo !in byId || byId[replyTo]?.content == Content.Deleted)) replyTo = null }
    val contact by remember(username) { container.store.observeContact(username) }.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()

    val photoError by photos.failed.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.applicationContext.contentResolver
    val context = LocalContext.current.applicationContext
    val videos = remember { VideoPreparer(context) }
    val videoSender = viewModel<VideoSender>(key = "video/$username")
    val videoError by videoSender.failed.collectAsStateWithLifecycle()
    var recordingFile by rememberSaveable { mutableStateOf<String?>(null) }
    var callError by rememberSaveable { mutableStateOf<Int?>(null) }
    var cameraError by rememberSaveable { mutableStateOf<Int?>(null) }
    val camera = rememberLauncherForActivityResult(RecordVideo()) {
        container.door.onPicked()
        // Manche Kameras melden einen Abbruch, obwohl der Film da ist. Es zählt die Datei.
        val file = recordingFile?.let { File(VideoPreparer.folder(context), it) }
        recordingFile = null
        if (file != null && file.length() > 0) videoSender.open(videos, Uri.fromFile(file), file) else file?.delete()
    }
    val record = {
        val file = File(VideoPreparer.folder(context), UUID.randomUUID().toString() + ".mp4").apply { createNewFile() }
        recordingFile = file.name
        container.door.onPick(HiddenDoor.RECORD_MILLIS)
        try {
            camera.launch(FileProvider.getUriForFile(context, context.packageName + ".files", file))
        } catch (_: ActivityNotFoundException) {
            container.door.onPicked()
            recordingFile = null
            file.delete()
            cameraError = R.string.video_no_camera
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) record() else cameraError = R.string.video_camera_denied
    }
    VideoDraft(videoSender, videos, mayOnce = true) {
        val target = replyTo
        val once = videoSender.draft.value?.once == true
        videoSender.send(videos) {
            if (once) container.client.sendOnceVideo(username, it.mp4, it.width, it.height, it.durationMillis, target)
            else container.client.sendVideo(username, it.mp4, it.width, it.height, it.durationMillis, it.preview, target)
            replied(target)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        container.door.onPicked()
        if (uri != null && resolver.getType(uri)?.startsWith("video/") == true) videoSender.open(videos, uri)
        else if (uri != null) photos.open(resolver, uri)
    }

    val recorder = recorderFor(username)
    val recording by recorder.state.collectAsStateWithLifecycle()
    val player = viewModel<VoicePlayer>()

    val wallpapers by container.wallpapers.chosen.collectAsStateWithLifecycle()
    val wallpaper = container.wallpapers.of(username, wallpapers)
    val photo = wallpaperPhoto(container, wallpaper)
    val clear = bubbleLimits(wallpaper.background).at(wallpaper.clear)
    val textSize by container.settings.textSize.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var visible by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        visible = true
        now = System.currentTimeMillis()
        container.visibleChat = username
        onPauseOrDispose {
            visible = false
            container.visibleChat = null
            recorder.stop()
            player.pause()
        }
    }
    val activity = LocalActivity.current
    // Beim Drehen bleibt die Stelle erhalten, sonst verschwindet der Ton aus dem Speicher, sobald der Chat nicht mehr zu sehen ist.
    LifecycleStartEffect(username) { onStopOrDispose { if (activity?.isChangingConfigurations != true) player.stop() } }
    val viewer = viewModel<OnceViewer>(key = "once/$username")
    val once by viewer.shown.collectWhileVisible()
    // Nur Drehen übersteht es. Verlassen, Sperren und ein anderer Chat schließen es für immer.
    LifecycleStartEffect(username) {
        viewer.visible = true
        onStopOrDispose {
            if (activity?.isChangingConfigurations != true) {
                viewer.visible = false
                viewer.close()
            }
        }
    }
    once?.let { open ->
        OnceDialog(open, viewer::close)
        // Zurückgenommen oder abgelaufen, während es offen ist.
        LaunchedEffect(open, loaded) {
            if (loaded?.none { !it.outgoing && it.id == open.message.id && it.content is Content.Once } == true) viewer.close()
        }
        LaunchedEffect(open) {
            awaitPhoneCall(context.getSystemService(AudioManager::class.java))
            viewer.close()
        }
        LaunchedEffect(open) {
            // Ein Gespräch, das schon lief, stört nicht. Ein neues schon.
            container.calls.state.map { it is CallState.Call && it !is CallState.Ended }.distinctUntilChanged().drop(1).collect { if (it) viewer.close() }
        }
    }
    // Gelöscht oder abgelaufen: Dann darf auch der Ton nicht weiterlaufen.
    LaunchedEffect(loaded) {
        val key = player.state.value.key
        if (key != null && loaded?.none { voiceKey(it) == key && it.content != Content.Deleted } == true) player.stop()
    }
    LaunchedEffect(visible, messages, reactionRows) {
        if (visible && (messages.any { !it.read } || reactionRows.any { !it.read })) withContext(Dispatchers.IO) { container.markRead(username) }
    }

    // Die Liste hält sonst die alte Nachricht fest, und neue blieben unsichtbar unter dem Rand.
    // Wer weiter oben liest, wird nur durch eigene Nachrichten nach unten geholt.
    val list = rememberLazyListState()
    // Die Liste verschwindet, solange die App nicht zu sehen ist. Ein offenes Video und seine Stelle bleiben so.
    val rows = rememberSaveableStateHolder()
    var highlighted by remember { mutableStateOf<String?>(null) }
    fun jumpTo(id: String) {
        val index = messages.asReversed().indexOfFirst { it.id == id }
        if (index >= 0) scope.launch {
            list.animateScrollToItem(index)
            highlighted = id
            delay(1_200)
            if (highlighted == id) highlighted = null
        }
    }
    // Eine Änderung oder Absage steht nur in der Karte weiter oben. Ist die nicht zu sehen, sagt es eine Zeile unten.
    var changedMeeting by rememberSaveable { mutableStateOf<String?>(null) }
    val changedNow = messages.lastOrNull { !it.outgoing && !it.read && (it.content as? Content.Text)?.meeting?.changedAt != null }
    LaunchedEffect(changedNow) { if (changedNow != null) changedMeeting = changedNow.id }
    val changedShown by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.any { it.key == "false$changedMeeting" } } }
    LaunchedEffect(changedMeeting, changedShown) { if (changedShown) changedMeeting = null }
    val newest = messages.lastOrNull()
    val shown = remember { arrayOfNulls<String>(1) }
    SideEffect {
        // Noch nicht oder gerade nicht gelesen: Dann ist auch nichts verschwunden.
        if (loaded == null) return@SideEffect
        val key = newest?.let(::listKey)
        // Ist die bisher letzte Nachricht gelöscht, kam nichts Neues dazu.
        if (key != null && key != shown[0] && (shown[0] == null || messages.any { listKey(it) == shown[0] })) {
            // Nicht nach der Position fragen: Die Liste kann schon verschoben sein, bevor das hier läuft.
            val wasAtBottom = shown[0] == null || list.layoutInfo.visibleItemsInfo.any { it.key == shown[0] }
            if (newest.outgoing || wasAtBottom) list.requestScrollToItem(0)
        }
        shown[0] = key
    }

    val statuses by container.client.statuses.collectAsStateWithLifecycle()
    val chatColor = chatColor(username, title)
    val colorful = LocalStyle.current == AppStyle.COLORFUL
    Scaffold(topBar = { StyledHeader(chatColor) {
        GrowingTopBar(
            colors = headerBarColors(chatColor),
            title = {
                Row(Modifier.clickable(enabled = contact?.request != true, onClick = onContact), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val ring = Color.White.takeIf { colorful }
                    if (groupId == null) Avatar(username, 38.dp, verified = contact?.verified == true, ring = ring) else Avatar(title, 38.dp, user = null, ring = ring)
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        HeaderLines {
                            statusText(statusFor(contact, statuses))?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                            contact?.takeIf { it.nickname != null }?.let { Text(it.ownTitle, style = MaterialTheme.typography.labelSmall) }
                            group?.let {
                                Text(
                                    pluralStringResource(R.plurals.group_people, it.members.size, it.members.size),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            (contact?.timer ?: group?.timer)?.let {
                                Text(
                                    stringResource(R.string.timer_active, timerLabel(LocalContext.current, it)),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
            },
            navigationIcon = { BackButton(onBack) },
            actions = {
                val reachable = contact?.let { it.listed && !it.request && !it.blocked && it.pendingIdentityKey == null } == true
                if (groupId == null && reachable) CallButtons(container, username) { callError = it }
            },
        )
    } }) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()) {
            ConnectionBanner(container)
            contact?.takeIf { it.request }?.let {
                RequestCard(container, it)
                return@Column
            }
            if (contact?.pendingIdentityKey != null) KeyChangeCard(container, username, onVerify)
            if (groupId == null && mismatchInGroup(container, username)) KeyStrip(stringResource(R.string.group_key_single_chat, title), onVerify)
            group?.takeIf { it.status == GroupStatus.ACTIVE }?.let { GroupKeyNotice(container, it, members, onVerifyMember, onContact) }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                ChatBackdrop(wallpaper, photo, Modifier.matchParentSize(), steady = true)
                if (loaded != null) rows.SaveableStateProvider("messages") {
                    LazyColumn(
                        Modifier.fillMaxSize().testTag("messages"),
                        state = list,
                        reverseLayout = true,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        itemsIndexed(messages.asReversed(), key = { _, message -> listKey(message) }) { index, message ->
                            val before = messages.getOrNull(messages.lastIndex - index - 1)
                            // Der Trenner gehört zur Nachricht. Als eigener Eintrag brächte er das Mitlaufen der Liste durcheinander.
                            Column(Modifier.fillMaxWidth().padding(top = if (follows(before, message)) 2.dp else 8.dp)) {
                                if (before == null || daysAgo(before.timestamp, message.timestamp) != 0L) {
                                    Pill(dayText(LocalContext.current, message.timestamp, maxOf(now, messages.last().timestamp)))
                                }
                                val content = message.content
                                if (content is Content.Timer) TimerNotice(container, message, content)
                                else if (content is Content.GroupNotice) Pill(groupNotice(LocalContext.current, message, content, nameLookup()))
                                else if (content is Content.CallNotice) Pill(callNotice(LocalContext.current, message.outgoing, content))
                                else {
                                    val answer = canAnswer(message) && contact?.blocked != true && (groupId == null || group?.status == GroupStatus.ACTIVE)
                                    MessageBubble(
                                        container, player, message, textSize, clear, reactions[message.id], content?.replyTo?.let { byId[it] },
                                        highlighted == message.id, showSender = message.sender != null && !follows(before, message), onQuote = ::jumpTo, onReply = if (answer) ({ replyTo = message.id }) else null,
                                        meeting = meetings[message.id], poll = polls[message.id], active = answer, onChange = { onMeeting(message.id) }, onOnce = { viewer.open(container, message) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            changedMeeting?.let(byId::get)?.takeIf { !changedShown }?.let { message ->
                (message.content as? Content.Text)?.meeting?.let { meeting ->
                    Text(
                        meetingText(context, meeting),
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).clickable(role = Role.Button) { jumpTo(message.id) }
                            .testTag("meetingHint").heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            when (group?.status) {
                GroupStatus.INVITED -> return@Column InvitationBar(container, group!!)
                GroupStatus.LEFT, GroupStatus.REMOVED -> return@Column Text(
                    stringResource(R.string.group_not_member), Modifier.fillMaxWidth().clickable(onClick = onContact).padding(16.dp),
                    textAlign = TextAlign.Center,
                )
                else -> Unit
            }
            if (contact?.blocked == true) {
                BlockedBar(container, username)
                return@Column
            }
            (photoError ?: videoError ?: cameraError ?: callError)?.let {
                Text(stringResource(it), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
            }
            (recording as? RecorderViewModel.State.Idle)?.error?.let {
                Text(stringResource(it), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
            }
            replyTo?.let(byId::get)?.let { ReplyBar(it) { replyTo = null } }
            if (recording !is RecorderViewModel.State.Idle) {
                RecordingBar(recorder, recording) {
                    val target = replyTo
                    recorder.send {
                        container.client.sendVoice(username, it.audio, it.durationMillis, target)
                        replied(target)
                    }
                }
                return@Column
            }
            val pick = {
                cameraError = null
                photos.failed.value = null
                container.door.onPick()
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
            MessageInput(recorder, onPick = pick, onRecord = {
                cameraError = null
                if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) record()
                else cameraPermission.launch(Manifest.permission.CAMERA)
            }, onMeeting = { onMeeting(null) }, onPoll = onPoll, textSize, replyTo, shared, onShared, recentStickers, onSticker = { sticker ->
                val target = replyTo
                replyTo = null
                val text = stickerText(context, sticker)
                scope.launch(Dispatchers.IO + NonCancellable) { container.client.sendSticker(username, sticker.id, text, target) }
            }, onSend = { text ->
                val target = replyTo
                replyTo = null
                scope.launch(Dispatchers.IO + NonCancellable) { container.client.sendText(username, text, target) }
            })
        }
    }
}

/** Hörer und Kamera. Fragt beim ersten Mal nach dem, was der Anruf braucht. Ohne Kamera wird es ein Sprachanruf. */
@Composable
private fun CallButtons(container: AppContainer, username: String, onError: (Int?) -> Unit) = CallActions(container, username, onError) { onVoice, onVideo ->
    IconButton(onVideo) { Icon(painterResource(R.drawable.ic_videocam), stringResource(R.string.call_video)) }
    IconButton(onVoice) { Icon(Icons.Default.Call, stringResource(R.string.call)) }
}

/** Alles vor dem Anruf. Wie die beiden Knöpfe aussehen, bestimmt [buttons]. */
@Composable
internal fun CallActions(
    container: AppContainer, username: String, onError: (Int?) -> Unit, buttons: @Composable (onVoice: () -> Unit, onVideo: () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun allowed(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    fun call(video: Boolean) {
        onError(null)
        val camera = allowed(Manifest.permission.CAMERA)
        scope.launch {
            if (withContext(Dispatchers.IO) { container.calls.dial(username, video && camera) })
                context.startActivity(CallActivity.intent(context, cameraDenied = video && !camera))
            else onError(R.string.call_not_possible)
        }
    }
    var video by rememberSaveable { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (allowed(Manifest.permission.RECORD_AUDIO)) call(video) else onError(R.string.voice_permission)
    }
    fun start(withVideo: Boolean, asked: Boolean = false) {
        container.mobileVideoAsked = asked
        video = withVideo
        val needed = listOfNotNull(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA.takeIf { withVideo })
        if (needed.all(::allowed)) call(withVideo) else permission.launch(needed.toTypedArray())
    }
    if (asking) MobileVideoDialog(onStart = { never ->
        if (never) container.settings.setAskMobileVideo(false)
        asking = false
        start(withVideo = true, asked = true)
    }, onCancel = { asking = false })
    buttons({ start(withVideo = false) }) {
        if (container.settings.askMobileVideo.value && CallNetwork.isMobile(context)) asking = true else start(withVideo = true)
    }
}

@Composable
private fun BlockedBar(container: AppContainer, username: String) {
    val task = viewModel<TaskViewModel>(key = "unblock/$username")
    val state by task.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.blocked_info, displayName(username)))
        state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        TextButton({ task.start { container.client.setBlocked(username, false); "" } }, enabled = !state.busy) {
            Text(stringResource(R.string.unblock))
        }
    }
}

@Composable
private fun MessageInput(
    recorder: RecorderViewModel, onPick: () -> Unit, onRecord: () -> Unit, onMeeting: () -> Unit, onPoll: () -> Unit, textSize: TextSize, replyTo: String?,
    shared: String?, onShared: () -> Unit, recentStickers: List<Sticker>?, onSticker: (Sticker) -> Unit, onSend: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(shared) {
        if (shared == null) return@LaunchedEffect
        // Ein angefangener Text bleibt davor stehen.
        text = if (text.isBlank()) shared else text.trimEnd() + "\n" + shared
        onShared()
    }
    val focus = remember { FocusRequester() }
    var choosing by rememberSaveable { mutableStateOf(false) }
    // Wer gerade Sticker auswählt, will mit einem antworten.
    LaunchedEffect(replyTo) { if (replyTo != null && !choosing) focus.requestFocus() }
    val focusManager = LocalFocusManager.current
    val taps = remember { TapGuard(SystemClock::elapsedRealtime) }
    val touches = remember { MutableInteractionSource() }
    // Auch wenn das Feld den Fokus schon hat.
    LaunchedEffect(touches) { touches.interactions.collect { if (it is PressInteraction.Press) choosing = false } }
    BackHandler(choosing) { choosing = false }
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
            Box {
                var menu by remember { mutableStateOf(false) }
                IconButton({ menu = true }) {
                    Icon(Icons.Default.Add, stringResource(R.string.media_send))
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.media_pick)) }, { menu = false; onPick() })
                    DropdownMenuItem({ Text(stringResource(R.string.media_record)) }, { menu = false; onRecord() })
                    DropdownMenuItem({ Text(stringResource(R.string.meeting_propose)) }, { menu = false; onMeeting() })
                    DropdownMenuItem({ Text(stringResource(R.string.poll)) }, { menu = false; onPoll() })
                }
            }
            TextField(
                text, { text = it }, Modifier.weight(1f).focusRequester(focus).onFocusChanged { if (it.isFocused) choosing = false }.testTag("message"),
                textStyle = messageStyle(textSize), placeholder = { Text(stringResource(R.string.message_hint)) },
                maxLines = 5, isError = tooLong, shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    errorIndicatorColor = Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                trailingIcon = {
                    IconButton({
                        if (!choosing) focusManager.clearFocus()
                        choosing = !choosing
                    }, Modifier.testTag("stickerButton")) {
                        Icon(
                            painterResource(R.drawable.ic_sticker), stringResource(R.string.sticker_open),
                            tint = if (choosing) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                        )
                    }
                },
                interactionSource = touches,
            )
            Spacer(Modifier.width(8.dp))
            if (text.isEmpty()) MicrophoneButton(recorder)
            else FilledIconButton({ onSend(text); text = "" }, enabled = text.isNotBlank() && !tooLong) {
                Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.message_send))
            }
        }
        if (choosing) StickerPanel(recentStickers, { if (taps.allows(it)) onSticker(it) }, Modifier.padding(top = 4.dp))
    }
}

/** [onReply] ist null, wenn sich auf diese Nachricht nicht antworten lässt. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    container: AppContainer, player: VoicePlayer, message: StoredMessage, textSize: TextSize, clear: Clear, reactions: Reactions?,
    quoted: StoredMessage?, highlighted: Boolean, showSender: Boolean, onQuote: (String) -> Unit, onReply: (() -> Unit)?,
    meeting: MeetingView?, poll: PollView?, active: Boolean, onChange: () -> Unit, onOnce: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val sticker = (message.content as? Content.Text)?.let(::stickerOf)
    // Selbstlöschendes soll keine Kopie hinterlassen.
    val copyable = (message.content as? Content.Text)?.takeIf { it.expiresAfter == null && sticker == null }?.let { shortText(context, it) }
    var showDelivery by remember { mutableStateOf(false) }
    if (showDelivery) DeliveryDialog(container, message) { showDelivery = false }
    val openMenu = { menu = true }
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf(false) }
    if (deleting) {
        val forEveryone by produceState<Boolean?>(null, message) {
            value = withContext(Dispatchers.IO) { container.client.mayDeleteForEveryone(message) }
        }
        forEveryone?.let {
            DeleteDialog(
                it,
                onMine = { scope.launch(Dispatchers.IO + NonCancellable) { container.client.delete(message) } },
                onAll = { scope.launch(Dispatchers.IO + NonCancellable) { container.client.deleteForEveryone(message) } },
                onDismiss = { deleting = false },
            )
        }
    }
    val deleted = message.content == Content.Deleted
    val own = styleColors()
    val ink = if (message.outgoing && sticker == null) own.onOutgoing else colors.onSurface
    val alarm = if (message.outgoing && sticker == null) own.errorOnOutgoing else colors.error
    // Ein Sticker steht ohne Sprechblase da. Jede Schrift um ihn herum bekommt ein eigenes Feld, damit sie auf jedem Hintergrund lesbar ist.
    val field = if (sticker == null) Modifier else Modifier.padding(vertical = 1.dp).clip(RoundedCornerShape(12.dp)).background(incomingBubble(colors)).padding(horizontal = 8.dp, vertical = 3.dp)
    val sender = avatarColor(message.sender ?: message.chat).takeIf { LocalStyle.current == AppStyle.COLORFUL }
    val corners = if (message.outgoing) RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp) else RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)
    val glow by animateColorAsState(if (highlighted) colors.primary.copy(alpha = .25f) else Color.Transparent, label = "glow")
    var imageFailed by remember { mutableStateOf(false) }
    val contentFailed = imageFailed || message.content is Content.Voice && voiceFailed(player, message)
    // Erst wenn das Leuchten ganz verklungen ist, scheint wieder etwas durch.
    val glowing = highlighted || glow.alpha > 0f
    val look = if (sticker != null) BubbleLook(incomingBubble(colors), Color.Transparent, 0)
    else bubbleLook(own, colors, message.outgoing, clear, sender, message.state, glowing, contentFailed)
    val area by animateColorAsState(look.area, label = "area")
    SwipeToReply(onReply) {
        Column(
            Modifier.fillMaxWidth().clip(corners).background(glow),
            horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
        ) {
            Box {
                Column(
                    Modifier.widthIn(max = 300.dp).clip(corners)
                        .background(area)
                        .combinedClickable(
                            interactionSource = null, indication = null, onLongClickLabel = stringResource(R.string.message_actions),
                            onLongClick = openMenu, onClick = {},
                        )
                        .padding(horizontal = if (sticker == null) 12.dp else 4.dp, vertical = if (sticker == null) 8.dp else 2.dp),
                ) {
                    Haloed(look.solid, look.halo) {
                        if (showSender) Text(
                            displayName(message.sender.orEmpty()), field.halo(),
                            color = senderInBubble(avatarColor(message.sender.orEmpty()), tinted = sender != null && sticker == null, dark = !colors.isLight()),
                            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        message.content?.replyTo?.let { id ->
                            Quote(
                                quoted, ink,
                                Modifier.combinedClickable(
                                    onLongClickLabel = stringResource(R.string.message_actions), onLongClick = openMenu,
                                ) { onQuote(id) }.then(field).padding(bottom = if (sticker == null) 6.dp else 0.dp),
                            )
                        }
                        val words = (message.content as? Content.Text)?.takeIf { message.sender == null }
                        if (words?.toMoment == true || words?.toClip == true) Text(
                            stringResource(
                                if (words.toClip) { if (message.outgoing) R.string.clip_reply_out else R.string.clip_reply_in }
                                else if (message.outgoing) R.string.moment_reply_out else R.string.moment_reply_in,
                            ), Modifier.halo(),
                            color = ink, style = MaterialTheme.typography.labelSmall, fontStyle = FontStyle.Italic,
                        )
                        CompositionLocalProvider(LocalContentColor provides ink, LocalTextStyle provides messageStyle(textSize)) {
                            if (meeting != null) MeetingCard(container, meeting, active, look.solid, onChange)
                            else if (poll != null) PollCard(container, poll, active, look.solid, openMenu)
                            else MessageContent(container, player, message, look.solid, { imageFailed = it }, onOnce, openMenu)
                        }
                        if (deleted && message.outgoing) deletionState(message.state)?.let {
                            Text(stringResource(it), Modifier.halo(), color = ink, style = MaterialTheme.typography.labelSmall)
                        }
                        if (message.unsettled && !deleted) Text(
                            stringResource(R.string.message_unsettled), field.halo(),
                            color = if (message.outgoing) ink else colors.error, style = MaterialTheme.typography.labelSmall,
                        )
                        val details = !deleted && message.outgoing && Group.idOf(message.chat) != null && message.state != MessageState.NOT_DELIVERED
                        Row(
                            Modifier.align(Alignment.End).then(
                                if (details) Modifier.clickable(onClickLabel = stringResource(R.string.delivery_show)) { showDelivery = true }
                                else Modifier,
                            ).then(field).halo(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                clockText(LocalContext.current, message.timestamp), style = MaterialTheme.typography.labelSmall,
                                color = if (message.outgoing) ink else colors.onSurfaceVariant,
                            )
                            if (!deleted) StateSign(message.state, ink, alarm, onResend = if ((message.content as? Content.Once)?.gone == true) null else ({
                                scope.launch(Dispatchers.IO + NonCancellable) { container.client.resend(message.id) }
                            }))
                        }
                    }
                }
                MessageMenu(
                    menu, { menu = false }, reactions?.own,
                    onReact = if (onReply == null) null else ({ emoji ->
                        scope.launch(Dispatchers.IO + NonCancellable) { container.client.react(message.chat, message.id, emoji) }
                    }),
                    onReply = onReply,
                    onCopy = copyable?.let {
                        {
                            copyPrivately(context, it)
                            // Ab Android 13 bestätigt das System selbst.
                            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onDelete = { deleting = true },
                )
            }
            if (reactions != null) ReactionChip(reactions, openMenu)
        }
    }
}

/** Was unter „Nachricht gelöscht“ steht, solange der Auftrag nicht bei allen ist. */
private fun deletionState(state: MessageState) = when (state) {
    MessageState.WAITING, MessageState.BLOCKED_KEY_CHANGE, MessageState.BLOCKED_GROUP_KEY -> R.string.delete_waiting
    MessageState.NOT_DELIVERED -> R.string.delete_failed
    else -> null
}

/** Schreibt dieselbe Person kurz danach weiter, rücken die Blasen zusammen. */
private fun follows(before: StoredMessage?, message: StoredMessage) = before != null && before.outgoing == message.outgoing &&
    before.sender == message.sender && before.content !is Content.Timer && before.content !is Content.GroupNotice && before.content !is Content.CallNotice && message.timestamp - before.timestamp in 0..FOLLOW_MILLIS

/** Hinweis mitten im Chat, auf jedem Hintergrund lesbar. */
@Composable
private fun Pill(text: String) = Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), Alignment.Center) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(12.dp)).background(incomingBubble(MaterialTheme.colorScheme))
            .padding(horizontal = 12.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun TimerNotice(container: AppContainer, message: StoredMessage, content: Content.Timer) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Pill(timerNotice(LocalContext.current, displayName(message.chat), message.outgoing, content.seconds))
        StateSign(message.state, MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.error, onResend = {
            scope.launch(Dispatchers.IO + NonCancellable) { container.client.resend(message.id) }
        })
    }
}

@Composable
private fun MessageContent(
    container: AppContainer, player: VoicePlayer, message: StoredMessage, solid: Color, onImageFailed: (Boolean) -> Unit, onOnce: () -> Unit, onLongPress: () -> Unit,
) {
    when (val content = message.content) {
        is Content.Text -> stickerOf(content)?.let { StickerPicture(it, Modifier.width(144.dp)) } ?: LinkedText(shortText(LocalContext.current, content), solid, Modifier.halo(), onLongPress)
        is Content.Image -> ChatImage(container, message, content, onImageFailed, onLongPress)
        is Content.Once -> OnceTile(container, message, content, solid, onImageFailed, onOnce, onLongPress)
        // Weiße Schrift auf dunklem Grund, auch beim Abspielen im Vollbild. Ein Schein in Blasenfarbe würde sie dort nur trüben.
        is Content.Video -> Haloed(solid, 0) { ChatVideo(container, message, content, onLongPress) }
        is Content.Voice -> VoiceMessage(container, player, message, content, solid)
        // Steht als Hinweis ohne Sprechblase im Chat.
        is Content.Timer, is Content.Reaction, is Content.GroupNotice, is Content.CallNotice, is Content.InGroup, is Content.GroupState, Content.GroupLeave -> Unit
        Content.Unknown -> Text(stringResource(R.string.message_unknown), Modifier.halo(), fontStyle = FontStyle.Italic)
        Content.Deleted -> Text(stringResource(R.string.message_deleted), Modifier.halo(), fontStyle = FontStyle.Italic)
        null -> Text(stringResource(R.string.message_undecryptable), fontStyle = FontStyle.Italic)
    }
}

@Composable
private fun StateSign(state: MessageState, ink: Color, error: Color, onResend: (() -> Unit)?) {
    val style = MaterialTheme.typography.labelSmall
    when (state) {
        MessageState.WAITING -> Sign("🕓", stringResource(R.string.state_waiting), ink)
        MessageState.SENT -> Sign("✓", stringResource(R.string.state_sent), ink)
        MessageState.DELIVERED -> Sign("✓✓", stringResource(R.string.state_delivered), ink)
        // Die Datei ist schon weg, also gibt es nichts mehr zu senden.
        MessageState.NOT_DELIVERED -> if (onResend == null) Text(stringResource(R.string.state_not_delivered_final), color = error, style = style) else Text(
            stringResource(R.string.state_not_delivered), Modifier.clickable(onClick = onResend), color = error, style = style,
        )
        MessageState.BLOCKED_KEY_CHANGE -> Text(stringResource(R.string.state_blocked), color = error, style = style)
        MessageState.BLOCKED_GROUP_KEY -> Text(stringResource(R.string.state_group_key), color = error, style = style)
        MessageState.RECEIVED, MessageState.UNDECRYPTABLE -> Unit
    }
}

@Composable
private fun Sign(sign: String, description: String, ink: Color) = Text(
    sign, Modifier.semantics { contentDescription = description }, style = MaterialTheme.typography.labelSmall,
    color = ink,
)
