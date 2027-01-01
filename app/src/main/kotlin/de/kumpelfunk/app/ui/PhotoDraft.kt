package de.kumpelfunk.app.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import kotlinx.coroutines.ensureActive
import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.glows
import de.kumpelfunk.app.images.ImagePreparer
import de.kumpelfunk.app.images.PreparedImage
import de.kumpelfunk.app.images.decodeForDisplay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ein ausgewähltes Foto bis zum Senden. Übersteht das Drehen und liegt nur im Arbeitsspeicher. */
class PhotoSender : ViewModel() {
    data class Draft(
        val image: PreparedImage? = null, val preview: Bitmap? = null, val once: Boolean = false, val busy: Boolean = false, @param:StringRes val error: Int? = null,
    )

    val draft = MutableStateFlow<Draft?>(null)
    /** Fehler, nach dem es nichts mehr zu senden gibt. */
    val failed = MutableStateFlow<Int?>(null)
    private var job: Job? = null

    fun open(resolver: ContentResolver, uri: Uri) {
        if (draft.value?.busy == true) return
        close()
        failed.value = null
        draft.value = Draft()
        job = viewModelScope.launch {
            try {
                val (image, preview) = withContext(Dispatchers.IO) { ImagePreparer(resolver).prepare(uri).let { it to decodeForDisplay(it.jpeg, 1_200) } }
                draft.update { it?.copy(image = image, preview = preview) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Abgebrochenes meldet sich nicht mehr, sonst träfe es das nächste Foto.
                ensureActive()
                draft.value = null
                failed.value = errorText(e)
            }
        }
    }

    fun setOnce(once: Boolean) = draft.update { if (it?.busy == false) it.copy(once = once) else it }

    /** Lässt sich nicht mehr abbrechen: Die Nachricht könnte schon dastehen. */
    fun send(deliver: suspend (PreparedImage, once: Boolean) -> Unit) {
        val chosen = draft.value?.takeIf { !it.busy } ?: return
        val image = chosen.image ?: return
        draft.value = chosen.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { deliver(image, chosen.once) }
                draft.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                draft.value = chosen.copy(error = errorText(e))
            }
        }
    }

    fun close() {
        if (draft.value?.busy == true) return
        job?.cancel()
        draft.value = null
    }
}

/** Zeigt das gewählte Foto und fragt, ob es sich nur einmal ansehen lassen soll. */
@Composable
fun PhotoPage(draft: PhotoSender.Draft, onOnce: (Boolean) -> Unit, onBack: () -> Unit, onSend: () -> Unit) {
    BackHandler(onBack = onBack)
    Scaffold(
        Modifier.testTag("photoPage"), topBar = { PageBar(stringResource(R.string.photo_title), onBack) },
        containerColor = if (LocalBackdrop.current) Color.Transparent else MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp)) { val room = maxHeight; Column {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
                val preview = draft.preview
                if (preview != null) Image(
                    preview.asImageBitmap(), stringResource(R.string.chats_photo), Modifier.heightIn(max = minOf(440.dp, room * .45f)).clip(RoundedCornerShape(18.dp)), contentScale = ContentScale.Fit,
                ) else Box(Modifier.fillMaxWidth().heightIn(min = 240.dp), Alignment.Center) { if (draft.image == null) CircularProgressIndicator() }
                Group { OnceSwitch(draft.once, !draft.busy, onOnce) }
                Text(stringResource(R.string.once_limits), Modifier.fillMaxWidth().padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall)
            }
            draft.error?.let { Text(stringResource(it), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error) }
            Button(onSend, Modifier.fillMaxWidth().padding(vertical = 12.dp).heightIn(min = 52.dp).testTag("photoSend"), enabled = draft.image != null && !draft.busy) {
                Text(stringResource(R.string.video_send))
            }
        } }
    }
}

/** Gilt nur für dieses eine Foto oder Video. */
@Composable
fun OnceSwitch(once: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(once, enabled, Role.Switch, onChange).testTag("onceSwitch").padding(14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    Icon(painterResource(R.drawable.ic_once), null, Modifier.size(30.dp), tint = if (LocalStyle.current.glows) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    Column(Modifier.weight(1f)) {
        Text(stringResource(R.string.once), fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.once_hint), style = MaterialTheme.typography.bodySmall)
    }
    Switch(once, null, enabled = enabled)
}
