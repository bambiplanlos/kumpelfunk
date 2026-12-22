package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.images.ImagePreparer
import de.kumpelfunk.app.images.decodeForDisplay
import de.kumpelfunk.app.images.profilePicture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [versions] sagt, wer ein Bild hat und ob es noch dasselbe ist. */
class Pictures(val versions: Map<String, Long>, private val cache: LruCache<String, Bitmap>, private val read: (String) -> ByteArray?) {
    fun cached(name: String): Bitmap? = versions[name]?.let { cache["$name/$it"] }
    fun load(name: String): Bitmap? = cached(name) ?: versions[name]?.let { version ->
        read(name)?.let { decodeForDisplay(it, 320) }?.also { cache.put("$name/$version", it) }
    }
}

val LocalPictures = staticCompositionLocalOf { Pictures(emptyMap(), LruCache(1)) { null } }

@Composable
fun profilePictureOf(name: String): Bitmap? {
    val pictures = LocalPictures.current
    // key, damit unter einem neuen Namen nie kurz das alte Bild steht.
    return key(name) {
        val picture by produceState(pictures.cached(name), pictures.versions[name]) {
            value = withContext(Dispatchers.IO) { pictures.load(name) }
        }
        picture
    }
}

class PictureDraft : ViewModel() {
    var jpeg by mutableStateOf<ByteArray?>(null)
}

/** Eigenes Bild wählen oder entfernen. Verschickt wird es erst nach der Bestätigung. */
@Composable
fun ProfilePictureSettings(container: AppContainer, username: String) {
    val task = viewModel<TaskViewModel>(key = "picture")
    val state by task.state.collectAsStateWithLifecycle()
    val draft = viewModel<PictureDraft>()
    val resolver = LocalContext.current.applicationContext.contentResolver
    var removing by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) task.start {
            draft.jpeg = profilePicture(ImagePreparer(resolver).prepare(uri).jpeg)
            ""
        }
    }
    Group(stringResource(R.string.picture)) {
        ActionRow(
            painterResource(R.drawable.ic_image), stringResource(R.string.picture_choose), stringResource(R.string.picture_hint),
            enabled = !state.busy,
        ) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        if (username in LocalPictures.current.versions) {
            GroupDivider()
            ActionRow(
                rememberVectorPainter(Icons.Default.Delete), stringResource(R.string.picture_remove), enabled = !state.busy, danger = true,
            ) { removing = true }
        }
        state.error?.let { Text(stringResource(it), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
    }
    if (removing) ConfirmDialog(
        stringResource(R.string.picture_remove_question), stringResource(R.string.picture_remove_explain), R.string.picture_remove_confirm,
        { removing = false },
    ) { task.start { container.client.setPicture(null); "" } }
    draft.jpeg?.let { jpeg ->
        val preview by produceState<Bitmap?>(null, jpeg) { value = withContext(Dispatchers.IO) { decodeForDisplay(jpeg, 320) } }
        AlertDialog(
            onDismissRequest = { draft.jpeg = null }, title = { Text(stringResource(R.string.picture_question)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    preview?.let { Image(it.asImageBitmap(), null, Modifier.size(160.dp).clip(CircleShape)) }
                    Text(stringResource(R.string.picture_explain))
                }
            },
            confirmButton = {
                TextButton({ draft.jpeg = null; task.start { container.client.setPicture(jpeg); "" } }) { Text(stringResource(R.string.picture_use)) }
            },
            dismissButton = { TextButton({ draft.jpeg = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
