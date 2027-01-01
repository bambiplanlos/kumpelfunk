package de.kumpelfunk.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.MomentsNow
import de.kumpelfunk.app.images.decodeForDisplay
import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.moments.MomentState
import de.kumpelfunk.core.moments.StoredMoment
import de.kumpelfunk.core.net.ApiRejected
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PHOTO_MILLIS = 6_000
private const val STEP_MILLIS = 50
/** So lange nimmt eine neue Seite keinen Smiley an. */
private const val SMILEY_MILLIS = 700L
private const val SENT_MILLIS = 2_000L
private val SHADE = Color.Black.copy(alpha = .55f)

private sealed interface Shown {
    class Photo(val bitmap: Bitmap) : Shown
    class Film(val mp4: ByteArray) : Shown
    class Failed(val text: Int, val retry: Boolean = false) : Shown
}

/**
 * Zeigt die Momente aller in [tour] nacheinander. [now] ist null, solange nichts Frisches gelesen ist, dann bleibt es schwarz.
 * Was inzwischen gelöscht, abgelaufen, blockiert oder ausgeblendet ist, verschwindet auch hier sofort.
 */
@Composable
fun MomentViewer(container: AppContainer, now: MomentsNow?, tour: List<String>, me: String, onClose: () -> Unit) {
    var owner by rememberSaveable { mutableStateOf(tour.first()) }
    var id by rememberSaveable { mutableStateOf<String?>(null) }
    val close by rememberUpdatedState(onClose)
    // Oberhalb des Dialogs, denn sein Inhalt ist beim Verlassen der App weg: Angehaltenes bleibt so angehalten, eine angefangene Antwort erhalten.
    val playing = rememberSaveable(owner, id) { mutableStateOf(true) }
    val position = rememberSaveable(owner, id) { mutableIntStateOf(0) }
    val answer = rememberSaveable(owner, id) { mutableStateOf<String?>(null) }
    // Der eigene Name wird erst noch gelesen.
    val all = now?.all?.takeIf { me.isNotEmpty() }
    fun show(moment: StoredMoment?) {
        if (moment == null) return close()
        owner = moment.owner
        id = moment.id
    }
    val current = all?.at(owner, id)
    LaunchedEffect(all, owner, id) {
        if (all == null || current != null) return@LaunchedEffect
        // Ist der gezeigte Moment weg, ist Schluss. Ginge es von allein weiter, gälte der nächste als angesehen, ohne dass ihn jemand geöffnet hat.
        if (id == null) show(all.start(owner) ?: all.after(tour, owner, null)) else close()
    }
    FullScreenDialog(onClose, dismissOnClickOutside = false) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (all != null && current != null) key(owner, id) {
                MomentPage(
                    container, current, all.filter { it.owner == owner }, mine = owner == me, playing, position, answer, onClose = onClose,
                    onNext = { show(all.after(tour, owner, id)) }, onPrevious = { all.before(tour, owner, id)?.let(::show) },
                )
            }
        }
    }
}

@Composable
private fun MomentPage(
    container: AppContainer, moment: StoredMoment, siblings: List<StoredMoment>, mine: Boolean, playing: MutableState<Boolean>,
    position: MutableIntState, answer: MutableState<String?>, onClose: () -> Unit, onNext: () -> Unit, onPrevious: () -> Unit,
) {
    val context = LocalContext.current
    val name = if (mine) stringResource(R.string.moment_own) else displayName(moment.owner)
    var attempt by remember { mutableIntStateOf(0) }
    var broken by remember { mutableStateOf(false) }
    val next by rememberUpdatedState(onNext)
    val headphonesGone = LocalHeadphonesGone.current
    DisposableEffect(Unit) {
        val headphones = headphonesGone(context) { playing.value = false }
        onDispose { headphones.close() }
    }
    // Wer sich die Seite vorlesen lässt, braucht länger als sechs Sekunden.
    val reading = remember { context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled }
    val shown by produceState<Shown?>(null, attempt) {
        value = null
        value = withContext(Dispatchers.IO) { load(container, moment) }
    }
    val ready = shown is Shown.Photo || shown is Shown.Film && !broken
    LaunchedEffect(ready) {
        if (ready && !mine) withContext(Dispatchers.IO + NonCancellable) { container.client.moments.markSeen(moment.owner, moment.id) }
    }
    if (shown is Shown.Photo) {
        LifecycleResumeEffect(Unit) { onPauseOrDispose { playing.value = false } }
        LaunchedEffect(playing.value) {
            if (reading) return@LaunchedEffect
            while (playing.value) {
                delay(STEP_MILLIS.toLong())
                position.intValue += STEP_MILLIS
                if (position.intValue >= PHOTO_MILLIS) return@LaunchedEffect next()
            }
        }
    }
    Box(Modifier.fillMaxSize(), Alignment.Center) {
        when (val state = shown) {
            null -> {
                val preview by produceState<Bitmap?>(null) { value = withContext(Dispatchers.IO) { decodeForDisplay(moment.content.preview, 480) } }
                preview?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, alpha = .5f) }
                CircularProgressIndicator()
            }
            is Shown.Photo -> Image(state.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            is Shown.Film -> if (!broken) VideoPlayer(
                state.mp4, moment.content.width, moment.content.height, playing, position, onEnd = { if (reading) playing.value = false else next() },
            ) { broken = true }
            is Shown.Failed -> Unit
        }
        val spoken = stringResource(if (moment.content.kind == MomentKind.VIDEO) R.string.moment_film else R.string.moment_picture, name)
        Gestures(playing, spoken, onNext, onPrevious, onClose)
        val problem = (shown as? Shown.Failed)?.text ?: R.string.video_broken.takeIf { broken }
        if (problem != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(problem), Modifier.padding(24.dp), color = Color.White, textAlign = TextAlign.Center)
            if ((shown as? Shown.Failed)?.retry == true) Button({ attempt++ }) { Text(stringResource(R.string.video_again)) }
        }
        if (ready && !playing.value) Icon(
            Icons.Default.PlayArrow, null, Modifier.size(64.dp).clip(CircleShape).background(SHADE).padding(12.dp), tint = Color.White,
        )
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding(), Arrangement.SpaceBetween) {
        Column(Modifier.fillMaxWidth().background(SHADE)) {
            val length = if (moment.content.kind == MomentKind.VIDEO) moment.content.durationMillis.coerceAtLeast(1) else PHOTO_MILLIS
            Progress(siblings.indexOfFirst { it.id == moment.id }, siblings.size) { position.intValue.toFloat() / length }
            Row(Modifier.padding(start = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Avatar(moment.owner, 36.dp)
                Column(Modifier.weight(1f)) {
                    Text(name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val (label, number) = momentAge(moment.sharedAt, System.currentTimeMillis())
                    Text(
                        if (label == R.string.moment_age_now) stringResource(label) else stringResource(label, number), color = Color.White,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (mine) DeleteOwn(container, moment, playing) else OthersMenu(container, moment, name, playing)
                IconButton(onClose) { Icon(Icons.Default.Close, stringResource(R.string.close), tint = Color.White) }
            }
        }
        Column(Modifier.fillMaxWidth().background(SHADE).padding(12.dp), Arrangement.spacedBy(8.dp)) {
            if (moment.content.text.isNotEmpty()) Text(
                moment.content.text, Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()), color = Color.White,
            )
            if (mine) OwnState(moment) else AnswerRow(container, moment, name, playing, answer)
        }
    }
}

private suspend fun load(container: AppContainer, moment: StoredMoment): Shown = try {
    val data = container.client.moments.load(moment.owner, moment.id)
    if (moment.content.kind == MomentKind.VIDEO) Shown.Film(data)
    else decodeForDisplay(data, 2048)?.let { Shown.Photo(it) } ?: Shown.Failed(R.string.image_broken)
} catch (_: AttachmentUnavailableException) {
    Shown.Failed(R.string.moment_gone)
} catch (_: IOException) {
    Shown.Failed(R.string.moment_retry, retry = true)
} catch (_: ApiRejected) {
    Shown.Failed(R.string.moment_retry, retry = true)
}

/** Links tippen geht zurück, sonst weiter. Halten hält an, nach unten wischen schließt. */
@Composable
private fun Gestures(playing: MutableState<Boolean>, spoken: String, onNext: () -> Unit, onPrevious: () -> Unit, onClose: () -> Unit) {
    val next by rememberUpdatedState(onNext)
    val previous by rememberUpdatedState(onPrevious)
    val close by rememberUpdatedState(onClose)
    val far = with(LocalDensity.current) { 96.dp.toPx() }
    val nextLabel = stringResource(R.string.moment_next)
    val previousLabel = stringResource(R.string.moment_previous)
    val pauseLabel = stringResource(if (playing.value) R.string.voice_pause else R.string.voice_play)
    Box(
        Modifier.fillMaxSize().testTag("moment").pointerInput(Unit) {
            var held = false
            detectTapGestures(
                onPress = {
                    held = false
                    tryAwaitRelease()
                    if (held) playing.value = true
                },
                onLongPress = {
                    // Schon Angehaltenes läuft nach dem Loslassen nicht von selbst los.
                    held = playing.value
                    playing.value = false
                },
                onTap = { if (!playing.value) playing.value = true else if (it.x < size.width / 3f) previous() else next() },
            )
        }.pointerInput(Unit) {
            var moved = 0f
            detectVerticalDragGestures(onDragStart = { moved = 0f }, onDragEnd = { if (moved > far) close() }) { _, by -> moved += by }
        }.semantics {
            contentDescription = spoken
            onClick(nextLabel) { next(); true }
            customActions = listOf(
                CustomAccessibilityAction(previousLabel) { previous(); true },
                CustomAccessibilityAction(pauseLabel) { playing.value = !playing.value; true },
            )
        },
    )
}

@Composable
private fun Progress(index: Int, count: Int, done: () -> Float) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).clearAndSetSemantics {}, Arrangement.spacedBy(4.dp),
) {
    for (part in 0 until count) LinearProgressIndicator(
        { if (part < index) 1f else if (part > index) 0f else done().coerceIn(0f, 1f) }, Modifier.weight(1f),
        color = Color.White, trackColor = Color.White.copy(alpha = .35f), gapSize = 0.dp, drawStopIndicator = {},
    )
}

@Composable
internal fun OwnState(moment: StoredMoment) {
    when (moment.state) {
        MomentState.SHARING -> Text(stringResource(R.string.moment_state_sharing), color = Color.White)
        MomentState.FAILED -> Text(stringResource(R.string.moment_state_failed), color = Color.White)
        MomentState.NO_ROOM -> Text(stringResource(R.string.clip_server_full), color = Color.White)
        else -> Unit
    }
    Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
        if (moment.state == MomentState.SHARED) Text(
            // Leer, wenn alle inzwischen versteckt sind.
            if (moment.recipients.isEmpty()) stringResource(R.string.moment_state_shared_only) else stringResource(R.string.moment_state_shared, names(moment.recipients)),
            color = Color.White,
        )
        if (moment.content.asks) Text(
            if (moment.seenBy.isEmpty()) stringResource(R.string.moment_seen_by_nobody) else stringResource(R.string.moment_seen_by, names(moment.seenBy)),
            color = Color.White,
        )
    }
}

@Composable
private fun names(users: Collection<String>): String = users.map { displayName(it) }.joinToString(", ")

@Composable
internal fun DeleteOwn(container: AppContainer, moment: StoredMoment, playing: MutableState<Boolean>) {
    var asking by rememberSaveable { mutableStateOf(false) }
    val task = viewModel<TaskViewModel>(key = "momentDelete/${moment.id}")
    val state by task.state.collectAsStateWithLifecycle()
    IconButton({ asking = true; playing.value = false }) { Icon(Icons.Default.Delete, stringResource(R.string.delete), tint = Color.White) }
    if (asking) ConfirmDialog(
        stringResource(if (moment.isClip) R.string.clip_delete_question else R.string.moment_delete_question),
        stringResource(if (moment.isClip) R.string.clip_delete_explain else R.string.moment_delete_explain), R.string.delete, { asking = false },
    ) { task.start { container.client.moments.delete(moment.id); "" } }
    state.error?.let { Problem(stringResource(it), task::reset) }
}

@Composable
internal fun Problem(text: String, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, text = { Text(text, Modifier.testTag("momentProblem")) },
    confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.close)) } },
)

/** [button] öffnet es. */
@Composable
internal fun OthersMenu(
    container: AppContainer, moment: StoredMoment, name: String, playing: MutableState<Boolean>,
    button: @Composable (onOpen: () -> Unit) -> Unit = { IconButton(it) { Icon(Icons.Default.MoreVert, stringResource(R.string.moment_more), tint = Color.White) } },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val own = ownUsername(container)
    val task = viewModel<TaskViewModel>(key = "momentBlock/${moment.owner}")
    val state by task.state.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var blocking by rememberSaveable { mutableStateOf(false) }
    var noMail by rememberSaveable { mutableStateOf(false) }
    Box {
        button { menu = true; playing.value = false }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text(stringResource(R.string.moment_mute)) }, {
                menu = false
                scope.launch(Dispatchers.IO + NonCancellable) { container.client.moments.mute(moment.owner, true) }
            })
            DropdownMenuItem({ Text(stringResource(if (moment.isClip) R.string.clip_report else R.string.moment_report)) }, {
                menu = false
                val time = dayText(context, moment.sharedAt, System.currentTimeMillis()) + ", " + clockText(context, moment.sharedAt)
                try {
                    context.startActivity(Intent(Intent.ACTION_SENDTO, reportUri(name, moment.owner, own, time, moment.isClip)))
                } catch (_: ActivityNotFoundException) {
                    noMail = true
                }
            }, leadingIcon = { Icon(painterResource(R.drawable.ic_flag), null) })
            DropdownMenuItem({ Text(stringResource(R.string.block)) }, { menu = false; blocking = true }, leadingIcon = { Icon(painterResource(R.drawable.ic_block), null) })
        }
    }
    if (blocking) ConfirmDialog(
        stringResource(R.string.block_question, name), stringResource(R.string.block_explain), R.string.block_confirm, { blocking = false },
    ) { task.start { container.client.setBlocked(moment.owner, true); "" } }
    val problem = state.error?.let { stringResource(it) } ?: stringResource(R.string.report_no_mail, CONTACT_MAIL).takeIf { noMail }
    if (problem != null) Problem(problem) { task.reset(); noMail = false }
    // Bleibt stehen, bis es feststeht: Sonst ist die Ansicht zu, bevor jemand erfährt, dass es nicht geklappt hat.
    if (state.busy) AlertDialog(
        onDismissRequest = {}, confirmButton = {},
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Text(stringResource(R.string.moment_blocking))
            }
        },
    )
}

/** Smileys oder Text. Beides kommt als normale Nachricht im Einzelchat an. */
@Composable
private fun AnswerRow(container: AppContainer, moment: StoredMoment, name: String, playing: MutableState<Boolean>, answer: MutableState<String?>) {
    val task = viewModel<TaskViewModel>(key = "momentAnswer/${moment.owner}/${moment.id}")
    val state by task.state.collectAsStateWithLifecycle()
    fun send(text: String) = task.start { container.client.sendText(moment.owner, text, toMoment = true); "" }
    // Springt die Ansicht genau beim Tippen weiter, ginge der Smiley sonst an den Nächsten.
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(SMILEY_MILLIS)
        armed = true
    }
    LaunchedEffect(state.result) {
        if (state.result == null) return@LaunchedEffect
        delay(SENT_MILLIS)
        task.reset()
    }
    if (answer.value != null) AnswerDialog(name, answer, { answer.value = null; playing.value = true }, ::send)
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        for (emoji in Content.REACTIONS) {
            val label = stringResource(R.string.react_with, emoji)
            Box(
                Modifier.size(44.dp).testTag("momentSmiley").clip(CircleShape).clickable(enabled = armed && !state.busy) { send(emoji) }.semantics { contentDescription = label },
                Alignment.Center,
            ) {
                val size = with(LocalDensity.current) { 24.dp.toSp() }
                Text(emoji, Modifier.clearAndSetSemantics {}, fontSize = size, lineHeight = size * 1.2f)
            }
        }
        IconButton({ playing.value = false; answer.value = "" }, enabled = !state.busy) {
            Icon(painterResource(R.drawable.ic_reply), stringResource(R.string.reply), tint = Color.White)
        }
    }
    val note = state.error ?: R.string.moment_sent.takeIf { state.result != null }
    if (note != null) Text(stringResource(note), Modifier.clip(RoundedCornerShape(8.dp)), color = Color.White)
}

@Composable
private fun AnswerDialog(name: String, answer: MutableState<String?>, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    val text = answer.value.orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(R.string.moment_reply_out)) },
        text = {
            OutlinedTextField(
                text, { answer.value = shorten(it, MAX_TEXT) }, Modifier.fillMaxWidth().testTag("momentAnswer"), maxLines = 5,
                supportingText = { Text(stringResource(R.string.moment_reply_hint, name)) },
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
            )
        },
        confirmButton = { TextButton({ onSend(text); onDismiss() }, enabled = text.isNotBlank()) { Text(stringResource(R.string.message_send)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
