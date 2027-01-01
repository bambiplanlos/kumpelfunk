package de.kumpelfunk.app.ui

import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import android.os.Bundle
import android.media.AudioManager
import android.app.Application
import android.app.Activity
import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.glows
import de.kumpelfunk.app.images.decodeForDisplay
import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.client.LoadReason
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.store.StoredMessage
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Farbe für Zeichen und Balken in einer Sprechblase. */
@Composable
internal fun bubbleAccent(): Color = if (LocalStyle.current.glows) MaterialTheme.colorScheme.primary else LocalContentColor.current

private enum class OnceState { LOADING, READY, UNLOADED, RETRY, LOST }

private suspend fun fetch(container: AppContainer, message: StoredMessage, reason: LoadReason): OnceState = withContext(Dispatchers.IO) {
    try {
        container.fetchOnce(message, reason)
        OnceState.READY
    } catch (_: AttachmentUnavailableException) {
        // Auf Vorrat heißt das meist nur: gerade kein freies Netz.
        if (reason == LoadReason.UNASKED) OnceState.UNLOADED else OnceState.LOST
    } catch (_: IOException) {
        OnceState.RETRY
    } catch (_: ApiRejected) {
        OnceState.RETRY
    }
}

/** Die Kachel. Sie zeigt nie eine Vorschau, auch nicht beim Absender. Geladen wird verschlossen, geöffnet erst mit [onOpen]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnceTile(container: AppContainer, message: StoredMessage, content: Content.Once, solid: Color, onFailed: (Boolean) -> Unit, onOpen: () -> Unit, onLongPress: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    val waiting = !message.outgoing && !content.gone
    val state by produceState(OnceState.LOADING, message.id, attempt, waiting) {
        value = OnceState.LOADING
        if (waiting) value = fetch(container, message, if (attempt > 0) LoadReason.TAPPED else if (content.isFilm) LoadReason.UNASKED else LoadReason.SEEN)
    }
    LaunchedEffect(state) { onFailed(state == OnceState.RETRY || state == OnceState.LOST) }
    val seen = !message.outgoing && content.gone
    val ink = LocalContentColor.current
    val accent = bubbleAccent()
    val action: (() -> Unit)? = if (!waiting || state == OnceState.LOST) null else ({ if (state == OnceState.READY) onOpen() else attempt++ })
    Row(
        Modifier.testTag("once/${message.id}").heightIn(min = 48.dp).widthIn(min = 190.dp).then(
            if (action == null) Modifier else Modifier.combinedClickable(
                onLongClickLabel = stringResource(R.string.message_actions), onLongClick = onLongPress, onClick = action,
            ),
        ),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).then(if (seen) Modifier.haloBacking(0.dp).border(1.5.dp, ink.copy(alpha = .6f), CircleShape) else Modifier.clip(CircleShape).background(accent)),
            Alignment.Center,
        ) {
            if (waiting && state == OnceState.LOADING) CircularProgressIndicator(Modifier.size(26.dp), color = solid, strokeWidth = 3.dp)
            else Icon(painterResource(R.drawable.ic_once), null, Modifier.size(26.dp), tint = if (seen) ink.copy(alpha = .7f) else solid)
        }
        Column(Modifier.halo()) {
            val faded = if (seen) ink.copy(alpha = .75f) else ink
            Text(stringResource(if (content.isFilm) R.string.chats_video else R.string.chats_photo), color = faded, fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(
                    when {
                        message.outgoing -> R.string.once
                        seen -> R.string.once_gone
                        state == OnceState.LOADING -> R.string.once_loading
                        state == OnceState.READY -> R.string.once_tap
                        state == OnceState.UNLOADED -> R.string.once_load
                        state == OnceState.RETRY -> R.string.once_retry
                        else -> R.string.once_lost
                    },
                ),
                color = faded, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/**
 * Was gerade einmal offen ist. Der Inhalt liegt nur hier im Arbeitsspeicher und übersteht so das Drehen. Auf dem Handy
 * ist er da schon gelöscht.
 */
class OnceViewer : ViewModel() {
    /**
     * [photo] fehlt bei einem Video und wenn sich das Bild nicht lesen ließ. [broken]: Die Datei hier ließ sich nicht einmal
     * entschlüsseln. Dann ist nichts zu sehen, und sie gilt weiter als ungeöffnet.
     */
    class Shown(val message: StoredMessage, val content: Content.Once, val photo: Bitmap?, val film: ByteArray?, val broken: Boolean = false)

    /** Ob gerade jemand zusehen kann. Wird es beim Öffnen falsch, bleibt alles ungeöffnet. */
    @Volatile var visible = true
    val shown = MutableStateFlow<Shown?>(null)
    private var job: Job? = null
    private var app: Application? = null

    /** Gleich nach dem Drehen ist die Seite noch nicht wieder da. Wer dann geht, für den muss es trotzdem zu sein. */
    private val leaving = object : ActivityStopped() {
        override fun onActivityStopped(activity: Activity) { if (!activity.isChangingConfigurations) close() }
    }

    override fun onCleared() {
        close()
        app?.unregisterActivityLifecycleCallbacks(leaving)
    }

    fun open(container: AppContainer, message: StoredMessage) {
        if (shown.value != null || job?.isActive == true) return
        val content = message.content as? Content.Once ?: return
        if (app == null) app = container.application.also { it.registerActivityLifecycleCallbacks(leaving) }
        job = viewModelScope.launch {
            val opened = withContext(Dispatchers.IO) {
                // Gefragt wird erst nach dem Entschlüsseln. Kam es so weit, ist die Datei heil.
                var intact = false
                val plain = try {
                    container.client.openOnce(message) { intact = true; visible && isActive }
                } catch (_: AttachmentUnavailableException) {
                    null
                } ?: return@withContext if (!intact && unopened(container, message)) Shown(message, content, null, null, broken = true) else null
                if (content.isFilm) Shown(message, content, null, plain) else Shown(message, content, decodeForDisplay(plain, 2048), null)
            }
            if (visible) shown.value = opened
        }
    }

    /** Ob die Datei noch daliegt und darauf wartet, geöffnet zu werden. Abgelaufen oder schon angesehen ist nicht beschädigt. */
    private fun unopened(container: AppContainer, message: StoredMessage) = container.client.hasAttachment(message) &&
        container.store.messages(message.chat).any {
            !it.outgoing && it.id == message.id && (it.content as? Content.Once)?.gone == false && (it.expiresAt ?: Long.MAX_VALUE) > System.currentTimeMillis()
        }

    fun close() {
        job?.cancel()
        shown.value = null
    }
}

private abstract class ActivityStopped : Application.ActivityLifecycleCallbacks {
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/** Endet, sobald es klingelt oder ein Gespräch beginnt, auch eins aus einer anderen App. Eins, das schon lief, stört nicht. */
internal suspend fun awaitPhoneCall(audio: AudioManager) {
    var before = audio.mode
    while (true) {
        delay(300)
        val now = audio.mode
        if (before == AudioManager.MODE_NORMAL && now != before) return
        before = now
    }
}

/** Bildschirmfotos sind hier immer gesperrt, auch wenn sie sonst erlaubt sind: Der Absender rechnet damit. */
@Composable
fun OnceDialog(shown: OnceViewer.Shown, onClose: () -> Unit) = FullScreenDialog(onClose, secure = true) { OnceView(shown, onClose) }

@Composable
fun OnceView(shown: OnceViewer.Shown, onClose: () -> Unit) {
    val head = @Composable { modifier: Modifier ->
        Row(modifier.fillMaxWidth().padding(4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.Default.Close, stringResource(R.string.close), tint = Color.White) }
            Column {
                Text(displayName(shown.message.sender ?: shown.message.chat), color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.once), color = Color.White, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    val foot = @Composable { modifier: Modifier ->
        Row(modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_once), null, Modifier.size(24.dp), tint = Color.White)
            Text(stringResource(R.string.once_closing), color = Color.White)
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).testTag("onceViewer"), Alignment.Center) {
        if (shown.film != null) Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            head(Modifier)
            Film(shown.film, shown.content)
            foot(Modifier)
        } else {
            if (shown.photo != null) ZoomableImage(shown.photo)
            else Text(stringResource(if (shown.broken) R.string.once_broken else R.string.image_broken), Modifier.padding(24.dp), color = Color.White)
            val shade = Color.Black.copy(alpha = .7f)
            head(
                Modifier.align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(shade, Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            )
            // Beschädigtes wird beim Schließen nicht gelöscht.
            if (!shown.broken) foot(
                Modifier.align(Alignment.BottomCenter).background(Brush.verticalGradient(listOf(Color.Transparent, shade)))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
            )
        }
    }
}

@Composable
private fun ColumnScope.Film(mp4: ByteArray, content: Content.Once) {
    val context = LocalContext.current
    var broken by remember { mutableStateOf(false) }
    val playing = rememberSaveable { mutableStateOf(true) }
    val position = rememberSaveable { mutableIntStateOf(0) }
    val headphonesGone = LocalHeadphonesGone.current
    DisposableEffect(Unit) {
        val headphones = headphonesGone(context) { playing.value = false }
        onDispose { headphones.close() }
    }
    // Ginge er mittendrin aus, wäre der Rest für immer weg. Nach dem Ende darf er es wieder.
    if (playing.value && !broken) KeepScreenOn()
    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
        if (broken) Text(stringResource(R.string.video_broken), Modifier.padding(24.dp), color = Color.White)
        else VideoPlayer(mp4, content.width, content.height, playing, position) { broken = true }
    }
}
