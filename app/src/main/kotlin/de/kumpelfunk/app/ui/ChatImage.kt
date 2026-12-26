package de.kumpelfunk.app.ui

import androidx.compose.material3.LocalContentColor
import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.images.decodeForDisplay
import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.client.LoadReason
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.store.StoredMessage
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface Loaded {
    class Ready(val bitmap: Bitmap) : Loaded
    class Failed(@param:StringRes val text: Int, val retry: Boolean = false) : Loaded
}

private suspend fun load(container: AppContainer, message: StoredMessage, maxSide: Int, reason: LoadReason): Loaded = withContext(Dispatchers.IO) {
    try {
        decodeForDisplay(container.loadAttachment(message, reason), maxSide)?.let { Loaded.Ready(it) }
            ?: Loaded.Failed(R.string.image_broken)
    } catch (_: AttachmentUnavailableException) {
        Loaded.Failed(R.string.image_unavailable)
    } catch (_: IOException) {
        Loaded.Failed(R.string.image_retry, retry = true)
    } catch (_: ApiRejected) {
        Loaded.Failed(R.string.image_retry, retry = true)
    }
}

/** [onFailed] erfährt, ob statt des Bildes gerade ein Fehler zu sehen ist. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun ChatImage(container: AppContainer, message: StoredMessage, content: Content.Image, onFailed: (Boolean) -> Unit, onLongPress: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var open by rememberSaveable { mutableStateOf(false) }
    val loaded by produceState<Loaded?>(null, message.id, attempt) {
        value = null
        value = load(container, message, 600, if (attempt == 0) LoadReason.SEEN else LoadReason.TAPPED)
    }
    LaunchedEffect(loaded) { onFailed(loaded is Loaded.Failed) }
    // Die Maße kommen vom Absender und können Unsinn sein.
    val ratio = if (content.width > 0 && content.height > 0) {
        (content.width.toFloat() / content.height).coerceIn(0.5f, 2f)
    } else 1f
    Box(Modifier.width(260.dp).aspectRatio(ratio).clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        when (val state = loaded) {
            null -> CircularProgressIndicator(Modifier.haloBacking(4.dp), color = LocalContentColor.current)
            is Loaded.Ready -> Image(
                state.bitmap.asImageBitmap(), stringResource(R.string.chats_photo),
                Modifier.fillMaxSize().combinedClickable(onLongClickLabel = stringResource(R.string.message_actions), onLongClick = onLongPress) { open = true }, contentScale = ContentScale.Crop,
            )
            is Loaded.Failed -> Text(
                stringResource(state.text), textAlign = TextAlign.Center,
                modifier = Modifier.clickable(enabled = state.retry) { attempt++ }.padding(16.dp),
            )
        }
    }
    if (open) ImageViewer(container, message, onClose = { open = false })
}

@Composable
private fun ImageViewer(container: AppContainer, message: StoredMessage, onClose: () -> Unit) {
    val loaded by produceState<Loaded?>(null, message.id) { value = load(container, message, 2048, LoadReason.TAPPED) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    FullScreenDialog(onClose) {
        Box(
            Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
                detectTransformGestures { _, pan, change, _ ->
                    zoom = (zoom * change).coerceIn(1f, 5f)
                    offset = if (zoom == 1f) Offset.Zero else Offset(
                        (offset.x + pan.x).coerceIn(-size.width * (zoom - 1) / 2, size.width * (zoom - 1) / 2),
                        (offset.y + pan.y).coerceIn(-size.height * (zoom - 1) / 2, size.height * (zoom - 1) / 2),
                    )
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            (loaded as? Loaded.Ready)?.let {
                Image(
                    it.bitmap.asImageBitmap(), stringResource(R.string.image_large),
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = offset.x
                        translationY = offset.y
                    },
                )
            }
            IconButton(onClose, Modifier.align(Alignment.TopEnd).safeDrawingPadding()) {
                Icon(Icons.Default.Close, stringResource(R.string.close), tint = Color.White)
            }
        }
    }
}
