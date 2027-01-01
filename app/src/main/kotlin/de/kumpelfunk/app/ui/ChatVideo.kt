package de.kumpelfunk.app.ui

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import android.content.ContentValues
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.provider.MediaStore
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.LocalActivity
import androidx.annotation.RequiresApi
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.audio.MemorySource
import de.kumpelfunk.app.audio.onHeadphonesGone
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.images.decodeForDisplay
import de.kumpelfunk.app.video.VideoPreparer
import de.kumpelfunk.app.video.VideoSender
import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.client.LoadReason
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.store.StoredMessage
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Auf die nächste Sekunde gerundet, denn Bild und Ton enden selten genau zusammen. */
private fun videoTime(millis: Int) = durationText((millis + 500) / 1000 * 1000)

private fun ratio(width: Int, height: Int, limit: ClosedFloatingPointRange<Float>) =
    if (width > 0 && height > 0) (width.toFloat() / height).coerceIn(limit) else 1f

@Composable
@OptIn(ExperimentalFoundationApi::class)
fun ChatVideo(container: AppContainer, message: StoredMessage, content: Content.Video, onLongPress: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val preview by produceState<android.graphics.Bitmap?>(null, message.id) {
        value = withContext(Dispatchers.IO) { decodeForDisplay(content.preview, 600) }
    }
    // Unterwegs erst beim Antippen, das schont das Datenvolumen. Fehler zeigt erst das Abspielen.
    LaunchedEffect(message.id) {
        if (!message.outgoing) withContext(Dispatchers.IO) {
            if (container.client.hasAttachment(message)) return@withContext
            try {
                container.loadAttachment(message, LoadReason.UNASKED)
            } catch (_: AttachmentUnavailableException) {
            } catch (_: IOException) {
            } catch (_: ApiRejected) {
            }
        }
    }
    Box(
        Modifier.width(260.dp).aspectRatio(ratio(content.width, content.height, 0.5f..2f)).clip(RoundedCornerShape(10.dp)).background(Color.Black)
            .combinedClickable(
                onClickLabel = stringResource(R.string.voice_play), onLongClickLabel = stringResource(R.string.message_actions),
                onLongClick = onLongPress,
            ) { open = true },
        Alignment.Center,
    ) {
        preview?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Box(Modifier.size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = .55f)), Alignment.Center) {
            Icon(Icons.Default.PlayArrow, stringResource(R.string.chats_video), Modifier.size(36.dp), tint = Color.White)
        }
        Text(
            videoTime(content.durationMillis.coerceIn(1_000, VideoPreparer.MAX_MILLIS)),
            Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = .55f))
                .padding(horizontal = 6.dp, vertical = 2.dp),
            color = Color.White,
        )
    }
    if (open) VideoViewer(container, message, content) { open = false }
}

/** Tests melden damit selbst, dass die Kopfhörer weg sind. */
val LocalHeadphonesGone = staticCompositionLocalOf<(Context, () -> Unit) -> AutoCloseable> { ::onHeadphonesGone }

private sealed interface Film {
    class Ready(val mp4: ByteArray) : Film
    class Failed(val text: Int, val retry: Boolean = false) : Film
}

@Composable
private fun VideoViewer(container: AppContainer, message: StoredMessage, content: Content.Video, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var broken by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<Int?>(null) }
    // Auch wenn Android die Seite neu aufbaut, läuft Angehaltenes nicht von selbst los.
    val playing = rememberSaveable { mutableStateOf(true) }
    // Hier oben, damit die Stelle auch das Neuladen nach dem Drehen übersteht.
    val position = rememberSaveable { mutableIntStateOf(0) }
    // Schon beim Laden, sonst finge es danach laut an.
    val headphonesGone = LocalHeadphonesGone.current
    DisposableEffect(Unit) {
        val headphones = headphonesGone(context) { playing.value = false }
        onDispose { headphones.close() }
    }
    val film by produceState<Film?>(null, message.id, attempt) {
        value = null
        value = withContext(Dispatchers.IO) {
            try {
                Film.Ready(container.loadAttachment(message))
            } catch (_: AttachmentUnavailableException) {
                Film.Failed(R.string.video_unavailable)
            } catch (_: IOException) {
                Film.Failed(R.string.video_retry, retry = true)
            } catch (_: ApiRejected) {
                Film.Failed(R.string.video_retry, retry = true)
            }
        }
    }
    FullScreenDialog(onClose) {
        Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
            when (val state = film) {
                null -> CircularProgressIndicator()
                is Film.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(state.text), Modifier.padding(24.dp), color = Color.White, textAlign = TextAlign.Center)
                    if (state.retry) Button({ attempt++ }) { Text(stringResource(R.string.video_again)) }
                }
                is Film.Ready -> if (broken) Text(stringResource(R.string.video_broken), Modifier.padding(24.dp), color = Color.White)
                else VideoPlayer(state.mp4, content.width, content.height, playing, position) { broken = true }
            }
            Row(Modifier.align(Alignment.TopEnd).safeDrawingPadding(), verticalAlignment = Alignment.CenterVertically) {
                val ready = film as? Film.Ready
                saved?.let { Text(stringResource(it), color = Color.White) }
                // Selbstlöschendes soll keine Kopie hinterlassen. Vor Android 10 ginge es nur mit Zugriff auf alle Dateien.
                if (ready != null && !broken && saved == null && content.expiresAfter == null && Build.VERSION.SDK_INT >= 29) TextButton({
                    scope.launch { saved = if (withContext(Dispatchers.IO) { saveToGallery(context, ready.mp4) }) R.string.video_saved else R.string.video_not_saved }
                }) { Text(stringResource(R.string.video_save), color = Color.White) }
                IconButton(onClose) { Icon(Icons.Default.Close, stringResource(R.string.close), tint = Color.White) }
            }
        }
    }
}

@RequiresApi(29)
private fun saveToGallery(context: Context, mp4: ByteArray): Boolean {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "Kumpelfunk-${System.currentTimeMillis()}.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Kumpelfunk")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val uri = try {
        resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
    } catch (_: IllegalStateException) { null } ?: return false
    return try {
        (resolver.openOutputStream(uri) ?: throw IOException()).use { it.write(mp4) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) == 1
    } catch (_: IOException) {
        resolver.delete(uri, null, null)
        false
    }
}

/**
 * Mit [onEnd] ohne Leiste zum Spulen, und am Ende geht es dort weiter. Mit [loop] läuft es ohne Leiste immer wieder von vorn, und der
 * Bildschirm bleibt an. Ohne [sound] bleibt auch andere Musik an.
 */
@Composable
internal fun VideoPlayer(
    mp4: ByteArray, width: Int, height: Int, state: MutableState<Boolean>, at: MutableIntState, onEnd: (() -> Unit)? = null,
    loop: Boolean = false, sound: Boolean = true, onBroken: () -> Unit,
) {
    val ended by rememberUpdatedState(onEnd)
    val manager = LocalContext.current.getSystemService(AudioManager::class.java)
    val activity = LocalActivity.current
    var ready by remember { mutableStateOf(false) }
    var playing by state
    var position by at
    val player = remember(mp4) { MediaPlayer() }
    val focus = remember(mp4) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(MOVIE)
            .setOnAudioFocusChangeListener { if (it < 0) playing = false }.build()
    }
    DisposableEffect(player) {
        player.setAudioAttributes(MOVIE)
        player.setOnPreparedListener {
            if (position > 0) player.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST)
            player.isLooping = loop
            ready = true
        }
        player.setOnCompletionListener {
            ended?.let { it(); return@setOnCompletionListener }
            playing = false
            position = 0
            player.seekTo(0)
        }
        player.setOnErrorListener { _, _, _ -> onBroken(); true }
        try {
            player.setDataSource(MemorySource(mp4))
            player.prepareAsync()
        } catch (_: IOException) {
            onBroken()
        }
        onDispose {
            player.release()
            manager.abandonAudioFocusRequest(focus)
        }
    }
    // Beim Drehen läuft es danach weiter, nach einem App-Wechsel bleibt es angehalten.
    LifecycleResumeEffect(player) { onPauseOrDispose { if (activity?.isChangingConfigurations != true) playing = false } }
    LaunchedEffect(ready, playing, sound) {
        if (!ready) return@LaunchedEffect
        if (sound) player.setVolume(1f, 1f) else player.setVolume(0f, 0f)
        if (!playing) {
            if (player.isPlaying) player.pause()
            return@LaunchedEffect
        }
        // Etwa während eines Telefonats.
        if (!sound) manager.abandonAudioFocusRequest(focus)
        else if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            playing = false
            return@LaunchedEffect
        }
        player.start()
        while (true) {
            position = player.currentPosition
            delay(200)
        }
    }
    Box(Modifier.fillMaxSize(), Alignment.Center) {
        AndroidView({ context ->
            TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var surface: Surface? = null
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        surface = Surface(texture).also { try { player.setSurface(it) } catch (_: IllegalStateException) { } }
                        // Angehalten kommt sonst kein Bild, wenn die Fläche erst nach dem Spulen da ist.
                        if (ready && !playing) try { player.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST) } catch (_: IllegalStateException) { }
                    }
                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        // Beim Schließen kann der Spieler schon freigegeben sein.
                        try { player.setSurface(null) } catch (_: IllegalStateException) { }
                        surface?.release()
                        return true
                    }
                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        }, Modifier.aspectRatio(ratio(width, height, 0.2f..5f)).testTag("videoPicture")) { it.keepScreenOn = loop && playing }
        if (onEnd == null && !loop) Row(
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            IconButton({ playing = !playing }, enabled = ready) {
                if (playing) Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.voice_pause), tint = Color.White)
                else Icon(Icons.Default.PlayArrow, stringResource(R.string.voice_play), tint = Color.White)
            }
            val length = if (ready) player.duration.coerceAtLeast(1) else 1
            Slider(
                position.toFloat().coerceIn(0f, length.toFloat()), { position = it.toInt(); player.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST) },
                Modifier.weight(1f), enabled = ready, valueRange = 0f..length.toFloat(),
            )
            Text(videoTime(position), Modifier.testTag("videoPosition"), color = Color.White)
        }
    }
}

private val MOVIE: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()

/** Zeigt das gewählte Video, lässt es kürzen und sendet es. Mit [mayOnce] gibt es den Schalter „Einmal ansehen“. */
@Composable
fun VideoDraft(sender: VideoSender, preparer: VideoPreparer, action: Int = R.string.video_send, mayOnce: Boolean = false, onSend: () -> Unit) {
    val state by sender.draft.collectAsStateWithLifecycle()
    val draft = state ?: return
    FullScreenDialog(sender::close, dismissOnClickOutside = false) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(16.dp)) { val room = maxHeight; Column(
            Modifier.fillMaxSize(),
            Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally,
        ) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                draft.frame?.let { Image(it.asImageBitmap(), stringResource(R.string.chats_video), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    ?: CircularProgressIndicator()
            }
            // Auf kleinen Bildschirmen rollt das hier, damit die Knöpfe darunter immer zu sehen sind.
            Column(Modifier.heightIn(max = room * .45f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                if (draft.durationMillis > 0) {
                    val busy = draft.progress != null
                    Text(
                        stringResource(R.string.video_part, videoTime(draft.from), videoTime(draft.to), videoTime(draft.to - draft.from)),
                        color = Color.White,
                    )
                    if (draft.durationMillis > draft.max) Text(stringResource(if (draft.max == VideoPreparer.MAX_MILLIS) R.string.video_max else R.string.moment_video_max), color = Color.White, textAlign = TextAlign.Center)
                    RangeSlider(
                        draft.from.toFloat()..draft.to.toFloat(), { sender.select(it.start.toInt(), it.endInclusive.toInt()) },
                        Modifier.testTag("videoRange"), enabled = !busy, valueRange = 0f..draft.durationMillis.toFloat(),
                        onValueChangeFinished = { sender.draft.value?.let { sender.show(preparer, it.from) } },
                    )
                }
                if (mayOnce && draft.durationMillis > 0) CompositionLocalProvider(LocalContentColor provides Color.White) {
                    OnceSwitch(draft.once, draft.progress == null, sender::setOnce)
                    if (draft.once) Text(stringResource(R.string.once_limits), style = MaterialTheme.typography.bodySmall)
                }
            }
            draft.error?.let { Text(stringResource(it), color = Color(0xFFFFB4AB), textAlign = TextAlign.Center) }
            draft.progress?.let {
                Text(stringResource(R.string.video_working), color = Color.White)
                LinearProgressIndicator({ it / 100f }, Modifier.fillMaxWidth())
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                TextButton(sender::close) { Text(stringResource(R.string.cancel), color = Color.White) }
                Button(onSend, enabled = draft.progress == null && draft.to > 0) { Text(stringResource(action)) }
            }
        } }
    }
}
