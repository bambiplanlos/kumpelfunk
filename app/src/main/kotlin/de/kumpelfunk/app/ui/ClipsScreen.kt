package de.kumpelfunk.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.Surface
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.scale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.FreeNetwork
import de.kumpelfunk.app.data.Net
import de.kumpelfunk.app.images.decodeForDisplay
import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.moments.StoredMoment
import de.kumpelfunk.core.net.ApiRejected
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tests sagen damit selbst, welches Netz da ist. */
val LocalNet = staticCompositionLocalOf<(Context) -> Flow<Net>> { FreeNetwork::watchNet }

private val SHADE = Color.Black.copy(alpha = .6f)
private const val SENT_MILLIS = 2_000L
/** Weicher Übergang. Hinter der Schrift ist er schon dunkel genug, auch auf Schnee. */
private val FADE = Brush.verticalGradient(0f to Color.Transparent, .25f to Color.Black.copy(alpha = .6f), 1f to Color.Black.copy(alpha = .8f))
private val SMILEYS = listOf("👍", "❤️", "😂", "😮", "🔥", "👏")
private const val END = "end"

/**
 * Clips zum Durchwischen, beginnend mit [start]. Mit [own] die eigenen, ohne Antworten und ohne Schlussseite. Die Reihenfolge steht beim Öffnen
 * fest, sonst spränge ein gerade angesehener nach hinten. Was inzwischen gelöscht, abgelaufen oder blockiert ist, verschwindet sofort.
 */
@Composable
fun ClipsScreen(container: AppContainer, start: String, own: Boolean, onClose: () -> Unit, onShare: () -> Unit) {
    val now by remember { container.store.observeClips() }.collectWhileVisible()
    val all = now?.let { if (own) it.own else it.others }
    var order by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    fun sort(clips: List<StoredMoment>) = ArrayList(clipOrder(clips).map { it.key })
    LaunchedEffect(all) { if (order == null && all != null) order = sort(all) }
    val keys = order
    // Oberhalb des Fensters, denn sein Inhalt ist beim Verlassen der App weg: Angehaltenes und eine angefangene Antwort bleiben so erhalten.
    if (keys == null || all == null && keys.isEmpty()) return FullScreenDialog(onClose, dismissOnClickOutside = false) { Box(Modifier.fillMaxSize().background(Color.Black)) }
    val shown = remember(all, keys) { all?.associateBy { it.key }?.let { clips -> keys.mapNotNull(clips::get) } }
    val pager = rememberPagerState(keys.indexOfFirst { it.substringAfter('/') == start.substringAfter('/') && (own || it == start) }.coerceAtLeast(0)) {
        (shown?.size ?: keys.size) + if (own) 0 else 1
    }
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    // Sofort und nicht erst danach, sonst bräche das Vorladen genau beim Weiterwischen ab.
    val current = if (shown == null) last else shown.getOrNull(pager.settledPage)?.key ?: END
    LaunchedEffect(current) { last = current }
    LaunchedEffect(shown) { if (own && shown?.isEmpty() == true) onClose() }
    val playing = rememberSaveable(current) { mutableStateOf(true) }
    val position = rememberSaveable(current) { mutableIntStateOf(0) }
    val answer = rememberSaveable(current) { mutableStateOf<String?>(null) }
    val sound = rememberSaveable { mutableStateOf(true) }
    /** Welcher gezeigte schon da ist. Erst dann lädt der nächste voraus. */
    var loaded by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val watch = LocalNet.current
    val net by remember { watch(context.applicationContext) }.collectAsStateWithLifecycle(null)
    val mobile by container.settings.mobileClips.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val headphonesGone = LocalHeadphonesGone.current
    DisposableEffect(playing) {
        val headphones = headphonesGone(context) { playing.value = false }
        onDispose { headphones.close() }
    }
    FullScreenDialog(onClose, dismissOnClickOutside = false) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (shown != null) {
                fun go(by: Int) = scope.launch { pager.animateScrollToPage((pager.settledPage + by).coerceIn(0, (pager.pageCount - 1).coerceAtLeast(0))) }
                VerticalPager(pager, Modifier.fillMaxSize().testTag("clips"), beyondViewportPageCount = 1, key = { shown.getOrNull(it)?.key ?: END }) { page ->
                    val clip = shown.getOrNull(page)
                    if (clip == null) TheEnd(shown.isEmpty()) {
                        scope.launch {
                            order = sort(all.orEmpty())
                            pager.scrollToPage(0)
                        }
                    } else ClipPage(
                        container, clip, own, active = clip.key == current,
                        ahead = net == Net.FREE && page == pager.settledPage + 1 && loaded == current && !own,
                        net, mobile, playing, position, answer, sound, onLoaded = { loaded = clip.key }, ::go,
                    )
                }
                TopBar(container, if (own) shown.firstOrNull { it.key == current } else null, own, playing, onClose, onShare)
            }
        }
    }
}

@Composable
private fun TopBar(container: AppContainer, mine: StoredMoment?, own: Boolean, playing: MutableState<Boolean>, onClose: () -> Unit, onShare: () -> Unit) = Row(
    Modifier.fillMaxWidth().safeDrawingPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically,
) {
    val known by container.client.moments.clipsAvailable.collectAsStateWithLifecycle()
    IconButton(onClose, Modifier.background(SHADE, CircleShape)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White) }
    Box(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        Text(
            stringResource(if (own) R.string.clips_own else R.string.clips), Modifier.background(SHADE, RoundedCornerShape(12.dp)).padding(horizontal = 8.dp, vertical = 2.dp).semantics { heading() },
            color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    if (mine != null) Box(Modifier.background(SHADE, CircleShape)) { DeleteOwn(container, mine, playing) }
    else if (!own && known) IconButton(onShare, Modifier.background(SHADE, CircleShape)) { Icon(Icons.Default.Add, stringResource(R.string.clip_share), tint = Color.White) }
}

@Composable
private fun TheEnd(empty: Boolean, onAgain: () -> Unit) = Box(
    Modifier.fillMaxSize().safeDrawingPadding().padding(top = 64.dp, start = 16.dp, end = 16.dp, bottom = 16.dp).testTag("clipsEnd"), Alignment.Center,
) {
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(24.dp), MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 48.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally,
        ) {
            if (empty) return@Column Text(stringResource(R.string.clips_empty), textAlign = TextAlign.Center)
            Box(Modifier.size(72.dp).border(2.dp, MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) {
                Icon(Icons.Default.Check, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Text(stringResource(R.string.clips_done), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.clips_done_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            OutlinedButton(onAgain, border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)) { Text(stringResource(R.string.clips_again)) }
        }
    }
}

@Composable
private fun ClipPage(
    container: AppContainer, clip: StoredMoment, own: Boolean, active: Boolean, ahead: Boolean, net: Net?, mobile: Boolean, playing: MutableState<Boolean>,
    position: MutableIntState, answer: MutableState<String?>, sound: MutableState<Boolean>, onLoaded: () -> Unit, go: (Int) -> Any,
) {
    val context = LocalContext.current
    val name = displayName(clip.owner)
    var asked by rememberSaveable { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    /** Liegt die Datei auf dem Handy? null, solange das noch nachgesehen wird. */
    var there by remember { mutableStateOf<Boolean?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var broken by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { there = withContext(Dispatchers.IO) { container.client.moments.isLoaded(clip.owner, clip.id) } }
    val may = own || clipMayLoad(net, mobile, asked)
    // Wird aus dem nächsten der gezeigte, lädt er einfach weiter.
    val wanted = there == false && (active && may || ahead)
    LaunchedEffect(active) { if (active && problem == R.string.clip_retry) attempt++ }
    LaunchedEffect(wanted, attempt) {
        if (!wanted) return@LaunchedEffect
        problem = null
        problem = withContext(Dispatchers.IO) { failure { container.client.moments.load(clip.owner, clip.id) } }
        if (problem == null) there = true
    }
    val film by produceState<ByteArray?>(null, active, there) {
        value = null
        if (!active || there != true) return@produceState
        var bytes: ByteArray? = null
        // Erst nach withContext zuweisen: Wer inzwischen weitergewischt hat, bekommt keinen zweiten Spieler.
        val trouble = withContext(Dispatchers.IO) {
            // Inzwischen kann sie Platz gemacht haben. Dann lädt sie nach denselben Regeln neu.
            if (!container.client.moments.isLoaded(clip.owner, clip.id)) null
            else failure { bytes = container.client.moments.load(clip.owner, clip.id) }
        }
        if (trouble != null) problem = trouble else if (bytes == null) there = false else value = bytes
    }
    LaunchedEffect(film != null, broken) {
        if (film == null) return@LaunchedEffect
        onLoaded()
        if (!own && !broken) withContext(Dispatchers.IO + NonCancellable) {
            container.client.moments.markSeen(clip.owner, clip.id)
            container.client.moments.trimClips(keep = clip.owner to clip.id)
        }
    }
    val tap = active && there == false && !may
    val text = clip.content.text
    BoxWithConstraints(Modifier.fillMaxSize(), Alignment.Center) {
        // Auf niedrigen Bildschirmen und bei großer Schrift ist für beschriftete Knöpfe untereinander kein Platz.
        val tight = maxHeight < 560.dp || LocalDensity.current.fontScale >= 1.3f
        val data = film
        val zoom = clipZoom(clip.content.width, clip.content.height, maxWidth.value, maxHeight.value)
        Box(Modifier.fillMaxSize().clipToBounds().graphicsLayer(scaleX = zoom, scaleY = zoom), Alignment.Center) {
            if (active && data != null && !broken) VideoPlayer(
                data, clip.content.width, clip.content.height, playing, position, loop = true, sound = sound.value,
            ) { broken = true }
            else Preview(clip, Modifier.fillMaxSize(), ContentScale.Fit, if (active) .6f else 1f, blurred = tap)
        }
        val spoken = when {
            own -> stringResource(R.string.clip_own_spoken, clipLeftText(clip))
            text.isEmpty() -> stringResource(R.string.clip_film, name)
            else -> stringResource(R.string.clip_film_text, name, text)
        }
        val press = stringResource(if (tap) R.string.clip_tap_to_load else if (playing.value) R.string.clip_pause else R.string.clip_play)
        val next = stringResource(R.string.clip_next)
        val previous = stringResource(R.string.clip_previous)
        Box(
            Modifier.fillMaxSize().testTag(if (active) "clip" else "clipBeside").clickable(
                remember { MutableInteractionSource() }, null, enabled = active, onClickLabel = press,
            ) { if (tap) asked = true else playing.value = !playing.value }.semantics {
                contentDescription = spoken
                customActions = listOf(
                    CustomAccessibilityAction(next) { go(1); true }, CustomAccessibilityAction(previous) { go(-1); true },
                )
            },
        )
        val trouble = problem ?: R.string.clip_broken.takeIf { broken }
        if (active) when {
            trouble != null -> Column(Modifier.padding(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                Text(stringResource(trouble), color = Color.White, textAlign = TextAlign.Center)
                if (trouble == R.string.clip_retry) Button({ asked = true; attempt++ }) { Text(stringResource(R.string.video_again)) }
            }
            tap -> Column(Modifier.padding(horizontal = 72.dp).testTag("clipTap"), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                Box(Modifier.size(64.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_download), null, tint = MaterialTheme.colorScheme.onPrimary)
                }
                // Das sagt schon die Fläche darunter.
                Text(stringResource(R.string.clip_tap_to_load), Modifier.clearAndSetSemantics { }, color = Color.White, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                Text(
                    if (net == Net.NONE) stringResource(R.string.clip_no_net) else stringResource(R.string.clip_mobile_size, clipSize(context, clip)),
                    color = Color.White, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                )
            }
            film == null -> CircularProgressIndicator()
            !playing.value && answer.value == null -> Icon(Icons.Default.PlayArrow, null, Modifier.size(64.dp).background(SHADE, CircleShape).padding(12.dp), tint = Color.White)
        }
        Column(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).fillMaxWidth()) {
            val buttons = @Composable { labels: Boolean -> SideButtons(container, clip, name, own, active, labels, playing, answer, sound) }
            if (!tight) Box(Modifier.align(Alignment.End).padding(end = 8.dp, bottom = 12.dp)) { Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) { buttons(true) } }
            else Row(Modifier.align(Alignment.End).padding(8.dp), Arrangement.spacedBy(8.dp)) { buttons(false) }
            Column(Modifier.fillMaxWidth().background(FADE).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).padding(start = 12.dp, end = 12.dp, top = 28.dp, bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(clip.owner, 40.dp)
                    Column {
                        Text(if (own) stringResource(R.string.home_you) else name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(clipWhen(clip), color = Color.White, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (text.isNotEmpty()) Text(text, Modifier.heightIn(max = if (tight) 72.dp else 140.dp).verticalScroll(rememberScrollState()), color = Color.White)
                if (own) OwnState(clip)
                LinearProgressIndicator(
                    { if (active) (position.intValue.toFloat() / clip.content.durationMillis.coerceAtLeast(1)).coerceIn(0f, 1f) else 0f },
                    Modifier.fillMaxWidth().clearAndSetSemantics { }, trackColor = Color.White.copy(alpha = .35f), gapSize = 0.dp, drawStopIndicator = {},
                )
            }
        }
    }
}

/** null, wenn es geklappt hat, sonst was dazu zu sagen ist. */
private suspend fun failure(load: suspend () -> Unit): Int? = try {
    load()
    null
} catch (_: AttachmentUnavailableException) {
    R.string.clip_gone
} catch (_: IOException) {
    R.string.clip_retry
} catch (_: ApiRejected) {
    R.string.clip_retry
}

@Composable
internal fun Preview(clip: StoredMoment, modifier: Modifier, scale: ContentScale, alpha: Float = 1f, blurred: Boolean = false) {
    val picture by produceState<Bitmap?>(null, clip.key, blurred) {
        value = withContext(Dispatchers.IO) {
            val sharp = decodeForDisplay(clip.content.preview, 480)
            // Winzig verkleinert und wieder vergrößert ist verschwommen, auch vor Android 12. In Schritten, sonst sieht man Klötze.
            if (!blurred || sharp == null) sharp
            else (0..3).fold(sharp.scale((sharp.width / 24).coerceAtLeast(1), (sharp.height / 24).coerceAtLeast(1))) { small, _ -> small.scale(small.width * 2, small.height * 2) }
        }
    }
    picture?.let { Image(it.asImageBitmap(), null, modifier, contentScale = scale, alpha = alpha) }
}

@Composable
private fun SideButtons(
    container: AppContainer, clip: StoredMoment, name: String, own: Boolean, active: Boolean, labels: Boolean, playing: MutableState<Boolean>, answer: MutableState<String?>, sound: MutableState<Boolean>,
) {
    /** Beim Smiley bleibt die Tastatur zu. */
    var typing by rememberSaveable { mutableStateOf(false) }
    val task = viewModel<TaskViewModel>(key = "clipAnswer/${clip.key}")
    val state by task.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.result) {
        if (state.result == null) return@LaunchedEffect
        answer.value = null
        playing.value = true
        delay(SENT_MILLIS)
        task.reset()
    }
    if (state.result != null) Text(stringResource(R.string.moment_sent), Modifier.background(SHADE, RoundedCornerShape(12.dp)).padding(horizontal = 8.dp, vertical = 2.dp), color = Color.White)
    fun answer(text: Boolean) {
        typing = text
        playing.value = false
        answer.value = ""
    }
    if (!own) {
        SideButton(painterResource(R.drawable.ic_smiley), stringResource(R.string.clip_smiley), labels) { answer(text = false) }
        SideButton(painterResource(R.drawable.ic_chat), stringResource(R.string.reply), labels) { answer(text = true) }
    }
    SideButton(
        painterResource(if (sound.value) R.drawable.ic_sound_on else R.drawable.ic_sound_off), stringResource(if (sound.value) R.string.clip_sound_on else R.string.clip_sound_off), labels,
        stringResource(if (sound.value) R.string.clip_turn_sound_off else R.string.clip_turn_sound_on),
    ) { sound.value = !sound.value }
    if (!own) OthersMenu(container, clip, name, playing) { open -> SideButton(rememberVectorPainter(Icons.Default.MoreVert), stringResource(R.string.moment_more), labels, onClick = open) }
    // Der Nachbar steht schon bereit und darf die Antwort nicht auch zeigen.
    if (!own && active && answer.value != null) AnswerSheet(name, answer, typing, state, onDismiss = { answer.value = null; task.reset(); playing.value = true }) {
        task.start { container.client.sendText(clip.owner, it, toClip = true); "" }
    }
}

/** [spoken] sagt, was das Antippen tut, wenn [label] nur den Zustand nennt. */
@Composable
private fun SideButton(icon: Painter, label: String, showLabel: Boolean, spoken: String = label, onClick: () -> Unit) = Column(
    Modifier.clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClick = onClick).semantics(mergeDescendants = true) { contentDescription = spoken }.widthIn(min = 56.dp),
    Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally,
) {
    Box(Modifier.size(48.dp).background(SHADE, CircleShape), Alignment.Center) { Icon(icon, null, tint = Color.White) }
    if (showLabel) Text(
        label, Modifier.clearAndSetSemantics { }.background(SHADE, RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 1.dp), color = Color.White, style = MaterialTheme.typography.labelSmall,
    )
}

/** Smiley oder Text. Beides kommt als normale Nachricht im Einzelchat an. Bleibt offen, bis es gespeichert ist. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AnswerSheet(name: String, answer: MutableState<String?>, typing: Boolean, state: TaskViewModel.State, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    val text = answer.value.orEmpty()
    val focus = remember { FocusRequester() }
    val context = LocalContext.current
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp).testTag("clipAnswer"), Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.clip_reply_to, name), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.clip_reply_hint), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                for (emoji in SMILEYS) {
                    val label = stringResource(R.string.clip_send_smiley, emoji, name)
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).clickable(enabled = !state.busy, role = Role.Button) { onSend(emoji) }.testTag("clipSmiley").semantics { contentDescription = label },
                        Alignment.Center,
                    ) {
                        val size = with(LocalDensity.current) { 28.dp.toSp() }
                        Text(emoji, Modifier.clearAndSetSemantics { }, fontSize = size, lineHeight = size * 1.2f)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                OutlinedTextField(
                    text, { answer.value = shorten(it, MAX_TEXT) }, Modifier.weight(1f).focusRequester(focus).testTag("clipAnswerText"), maxLines = 4,
                    label = { Text(stringResource(R.string.clip_reply_field, name)) }, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                )
                IconButton({ onSend(text) }, enabled = text.isNotBlank() && !state.busy) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.message_send)) }
            }
            state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        }
        // Wer sich vorlesen lässt, soll erst hören, worum es geht.
        LaunchedEffect(Unit) { if (typing && !context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) focus.requestFocus() }
    }
}
