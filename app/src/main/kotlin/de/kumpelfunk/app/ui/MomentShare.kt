package de.kumpelfunk.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.images.ImagePreparer
import de.kumpelfunk.app.images.InvalidImageException
import de.kumpelfunk.app.images.decodeForDisplay
import de.kumpelfunk.app.images.preview
import de.kumpelfunk.app.security.HiddenDoor
import de.kumpelfunk.app.video.RecordVideo
import de.kumpelfunk.app.video.TakePhoto
import de.kumpelfunk.app.video.VideoPreparer
import de.kumpelfunk.app.video.VideoSender
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.moments.MomentAudience
import de.kumpelfunk.core.moments.MomentException
import de.kumpelfunk.core.moments.MomentMedia
import de.kumpelfunk.core.moments.Moments
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Der Moment bis zum Teilen. Nur im Arbeitsspeicher, nichts davon wird gesichert. */
class MomentDraft : ViewModel() {
    val media = MutableStateFlow<MomentMedia?>(null)
    val text = MutableStateFlow("")
    /** null, solange die letzte Wahl noch nicht gelesen ist. */
    val audience = MutableStateFlow<MomentAudience?>(null)
    val cameraError = MutableStateFlow<Int?>(null)
    /** Nur bei Clips: Er ist gespeichert, die Seite kann zu. */
    val shared = MutableStateFlow(false)

    fun clear() {
        shared.value = false
        cameraError.value = null
        media.value = null
        text.value = ""
        audience.value = null
    }
}

/** Wer zur Wahl steht. Versteckte und Blockierte kommen hier nie vor. */
internal class MomentChoice(val people: List<Contact>, val groups: List<Group>) {
    private val names = people.map { it.username }.toSet()
    fun count(group: Group) = group.members.count(names::contains)

    /** Wer ihn bekäme. Gibt es die gewählte Gruppe nicht mehr, ist es niemand, nie stattdessen alle. */
    fun names(audience: MomentAudience): List<String> = when {
        audience.group != null -> groups.firstOrNull { it.id == audience.group }?.members.orEmpty().filter(names::contains)
        audience.people != null -> names.filter(audience.people.orEmpty()::contains)
        else -> names.toList()
    }

    fun count(audience: MomentAudience): Int = names(audience).size
}

@Composable
fun ShareMomentScreen(container: AppContainer, onDone: () -> Unit) {
    val draft = viewModel<MomentDraft>()
    val media by draft.media.collectAsStateWithLifecycle()
    val task = viewModel<TaskViewModel>(key = "moment")
    val state by task.state.collectAsStateWithLifecycle()
    // Jedes braucht einen eigenen Schlüssel: Unter demselben würfe eines der ViewModels das andere hinaus, mitten in der Arbeit.
    val photoTask = viewModel<TaskViewModel>(key = "momentPhoto")
    val sender = viewModel<VideoSender>(key = "momentVideo")
    LaunchedEffect(Unit) { if (draft.audience.value == null) draft.audience.value = withContext(Dispatchers.IO) { container.client.moments.audience() } }
    LaunchedEffect(state.result) {
        if (state.result == SHARED) {
            task.reset()
            draft.clear()
            onDone()
        }
    }
    val leave = {
        // Während des Speicherns ist nichts mehr zu verwerfen. Ein Foto, das erst noch aus einer Cloud kommt, hält niemanden auf.
        if (!state.busy) {
            photoTask.cancel()
            sender.close()
            sender.failed.value = null
            task.reset()
            draft.clear()
            onDone()
        }
    }
    BackHandler(onBack = leave)
    Scaffold(topBar = { PageBar(stringResource(R.string.moment_share), leave) }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(16.dp),
        ) {
            val chosen = media
            if (chosen == null) MomentSources(container, draft, photoTask, sender) else MomentComposer(container, draft, chosen, task, state)
        }
    }
}

private const val SHARED = "shared"

/** Mit [clip] nur Videos, und das Kürzen steht auf der eigenen Seite. */
@Composable
internal fun MomentSources(container: AppContainer, draft: MomentDraft, task: TaskViewModel, sender: VideoSender, clip: Boolean = false) {
    val state by task.state.collectAsStateWithLifecycle()
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    val videos = remember { VideoPreparer(context) }
    val videoError by sender.failed.collectAsStateWithLifecycle()
    val cameraError by draft.cameraError.collectAsStateWithLifecycle()
    // Lieber gleich sagen als nach Aufnahme, Text und Auswahl.
    val full by produceState<Int?>(null) {
        value = withContext(Dispatchers.IO) {
            val moments = container.client.moments
            if (clip) moments.clipsFull()?.let { errorText(MomentException(it, clip = true)) } else R.string.moment_too_many.takeIf { moments.full() }
        }
    }
    val enabled = !state.busy && full == null
    fun forgetErrors() {
        task.reset()
        sender.failed.value = null
        draft.cameraError.value = null
    }
    var file by rememberSaveable { mutableStateOf<String?>(null) }
    var filming by rememberSaveable { mutableStateOf(false) }

    fun photo(uri: Uri, taken: File? = null) = task.start {
        try {
            val image = ImagePreparer(resolver).prepare(uri)
            val small = preview(decodeForDisplay(image.jpeg, 480) ?: throw InvalidImageException())
            // Im Hauptthread, wo auch abgebrochen wird: Nach „Zurück“ taucht das Bild nicht mehr auf.
            withContext(Dispatchers.Main) { draft.media.value = MomentMedia(MomentKind.PHOTO, image.jpeg, image.width, image.height, small) }
            ""
        } finally {
            taken?.delete()
        }
    }
    /** Manche Kameras melden einen Abbruch, obwohl die Aufnahme da ist. Es zählt die Datei. */
    fun taken(): File? {
        container.door.onPicked()
        val result = file?.let { File(VideoPreparer.folder(context), it) }
        file = null
        return result?.takeIf { it.length() > 0 }.also { if (it == null) result?.delete() }
    }
    val camera = rememberLauncherForActivityResult(TakePhoto()) { taken()?.let { photo(Uri.fromFile(it), it) } }
    val recorder = rememberLauncherForActivityResult(RecordVideo(Moments.MAX_VIDEO_MILLIS)) {
        taken()?.let { sender.open(videos, Uri.fromFile(it), it, Moments.MAX_VIDEO_MILLIS) }
    }
    fun launch(launcher: ActivityResultLauncher<Uri>, ending: String) {
        val target = File(VideoPreparer.folder(context), UUID.randomUUID().toString() + ending).apply { createNewFile() }
        file = target.name
        container.door.onPick(HiddenDoor.RECORD_MILLIS)
        try {
            launcher.launch(FileProvider.getUriForFile(context, context.packageName + ".files", target))
        } catch (_: ActivityNotFoundException) {
            container.door.onPicked()
            file = null
            target.delete()
            draft.cameraError.value = R.string.video_no_camera
        }
    }
    fun capture() = if (filming) launch(recorder, ".mp4") else launch(camera, ".jpg")
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) capture() else draft.cameraError.value = R.string.video_camera_denied
    }
    fun ask(video: Boolean) {
        forgetErrors()
        filming = video
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) capture()
        else permission.launch(Manifest.permission.CAMERA)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        container.door.onPicked()
        if (uri != null && resolver.getType(uri)?.startsWith("video/") == true) sender.open(videos, uri, max = Moments.MAX_VIDEO_MILLIS)
        else if (uri != null && clip) draft.cameraError.value = R.string.error_invalid_video
        else if (uri != null) photo(uri)
    }
    if (!clip) VideoDraft(sender, videos, R.string.moment_next) {
        sender.send(videos) {
            // Im Hauptthread wie beim Foto: Nach „Zurück“ taucht es nicht mehr auf.
            withContext(Dispatchers.Main) { draft.media.value = MomentMedia(MomentKind.VIDEO, it.mp4, it.width, it.height, it.preview, it.durationMillis) }
        }
    }

    Group {
        ActionRow(painterResource(R.drawable.ic_image), stringResource(if (clip) R.string.clip_pick else R.string.moment_pick), enabled = enabled, modifier = Modifier.testTag("momentSources")) {
            forgetErrors()
            container.door.onPick()
            picker.launch(PickVisualMediaRequest(if (clip) ActivityResultContracts.PickVisualMedia.VideoOnly else ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        }
        if (!clip) {
            GroupDivider()
            ActionRow(painterResource(R.drawable.ic_switch_camera), stringResource(R.string.moment_photo), enabled = enabled) { ask(video = false) }
        }
        GroupDivider()
        ActionRow(
            painterResource(R.drawable.ic_videocam), stringResource(R.string.moment_record), stringResource(R.string.moment_record_hint),
            enabled = enabled,
        ) { ask(video = true) }
    }
    if (state.busy) CircularProgressIndicator()
    full?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    (state.error ?: videoError ?: cameraError)?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    Text(stringResource(if (clip) R.string.clip_explain else R.string.moment_explain))
    Note(stringResource(if (clip) R.string.clip_limits else R.string.moment_limits))
}

@Composable
private fun MomentComposer(container: AppContainer, draft: MomentDraft, media: MomentMedia, task: TaskViewModel, state: TaskViewModel.State) {
    val text by draft.text.collectAsStateWithLifecycle()
    val audience by draft.audience.collectAsStateWithLifecycle()
    val choice by remember {
        container.store.observeContacts().map { MomentChoice(container.client.moments.people(), container.client.moments.groups()) }.flowOn(Dispatchers.IO)
    }.collectAsStateWithLifecycle(null)
    val picture by produceState<android.graphics.Bitmap?>(null, media) {
        value = withContext(Dispatchers.IO) { decodeForDisplay(if (media.kind == MomentKind.PHOTO) media.data else media.preview, 1024) }
    }
    picture?.let {
        Image(
            it.asImageBitmap(), stringResource(if (media.kind == MomentKind.PHOTO) R.string.chats_photo else R.string.chats_video),
            Modifier.fillMaxWidth().heightIn(max = 280.dp), contentScale = ContentScale.Fit,
        )
    }
    OutlinedTextField(
        text, { draft.text.value = shorten(it, Moments.MAX_TEXT) }, Modifier.fillMaxWidth().testTag("momentText"), enabled = !state.busy,
        label = { Text(stringResource(R.string.moment_text)) }, supportingText = { Text("${text.length}/${Moments.MAX_TEXT}") }, maxLines = 4,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
    )
    val people = choice ?: return
    val chosen = audience ?: return
    val count = people.count(chosen)
    AudiencePicker(people, chosen, !state.busy) { draft.audience.value = it }
    state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    if (count == 0) Text(stringResource(R.string.moment_nobody), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Button(
        { task.start { container.client.moments.share(media, text, chosen); SHARED } },
        Modifier.fillMaxWidth().testTag("momentSubmit"), enabled = count > 0 && !state.busy,
    ) { Text(stringResource(R.string.moment_submit, count)) }
}

/** Schneidet kein Emoji in der Mitte durch. */
internal fun shorten(text: String, max: Int): String =
    if (text.length <= max) text else text.take(if (text[max - 1].isHighSurrogate()) max - 1 else max)

@Composable
internal fun AudiencePicker(choice: MomentChoice, audience: MomentAudience, enabled: Boolean, onChange: (MomentAudience) -> Unit) = Column {
    Text(
        stringResource(R.string.moment_who), Modifier.padding(bottom = 4.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
    )
    val byGroup = audience.group != null
    val byPeople = audience.group == null && audience.people != null
    Choice(stringResource(R.string.moment_everyone, choice.people.size), !byGroup && !byPeople, enabled, "everyone") { onChange(MomentAudience()) }
    if (choice.groups.isNotEmpty() || byGroup) Choice(stringResource(R.string.moment_group), byGroup, enabled, "group") {
        // Noch keine bestimmte gewählt, also bekommt ihn erst einmal niemand.
        if (!byGroup) onChange(MomentAudience(group = ""))
    }
    if (byGroup) {
        Text(stringResource(R.string.moment_group_hint), Modifier.padding(start = 48.dp), style = MaterialTheme.typography.bodySmall)
        for (group in choice.groups) Choice(
            group.name + "\n" + stringResource(R.string.moment_group_count, choice.count(group)), audience.group == group.id, enabled, "group/${group.id}",
            Modifier.padding(start = 32.dp),
        ) { onChange(MomentAudience(group = group.id)) }
    }
    Choice(stringResource(R.string.moment_people), byPeople, enabled, "people") { if (!byPeople) onChange(MomentAudience(people = emptyList())) }
    if (byPeople) for (contact in choice.people) {
        val names = audience.people.orEmpty()
        val on = contact.username in names
        PersonRow(
            contact, null,
            Modifier.padding(start = 32.dp).testTag("person/${contact.username}").toggleable(on, enabled = enabled, role = Role.Checkbox) {
                onChange(MomentAudience(people = if (it) names + contact.username else names - contact.username))
            },
        ) { Checkbox(on, onCheckedChange = null) }
    }
}

@Composable
private fun Choice(text: String, selected: Boolean, enabled: Boolean, tag: String, modifier: Modifier = Modifier, onSelect: () -> Unit) = Row(
    modifier.fillMaxWidth().testTag("audience/$tag").selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
        .heightIn(min = 48.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    RadioButton(selected, onClick = null, Modifier.padding(start = 8.dp))
    Text(text, Modifier.weight(1f))
}
