package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.glows
import de.kumpelfunk.app.video.InvalidVideoException
import de.kumpelfunk.app.video.VideoPreparer
import de.kumpelfunk.app.video.VideoSender
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.moments.MomentAudience
import de.kumpelfunk.core.moments.MomentMedia
import de.kumpelfunk.core.moments.Moments
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val STRIP = 48.dp
private val THUMB = 14.dp
private const val FRAMES = 8

/** Aufnehmen oder auswählen, dann auf einer Seite kürzen, beschriften und Leute wählen. Nichts davon wird gemerkt, bevor es geteilt ist. */
@Composable
fun ShareClipScreen(container: AppContainer, onBack: () -> Unit, onShared: () -> Unit) {
    val draft = viewModel<MomentDraft>(key = "clip")
    val picking = viewModel<TaskViewModel>(key = "clipPick")
    val sender = viewModel<VideoSender>(key = "clipVideo")
    val video by sender.draft.collectAsStateWithLifecycle()
    val shared by draft.shared.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { if (draft.audience.value == null) draft.audience.value = withContext(Dispatchers.IO) { container.client.moments.audience() } }
    LaunchedEffect(shared) {
        if (!shared) return@LaunchedEffect
        draft.clear()
        onShared()
    }
    val leave = {
        picking.cancel()
        sender.close()
        sender.failed.value = null
        draft.clear()
        onBack()
    }
    BackHandler(onBack = leave)
    Scaffold(
        topBar = { PageBar(stringResource(R.string.clip_share), leave) }, containerColor = if (LocalBackdrop.current) Color.Transparent else MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(16.dp),
        ) {
            if (shared) return@Column
            val chosen = video
            if (chosen == null) MomentSources(container, draft, picking, sender, clip = true) else ClipComposer(container, draft, sender, chosen)
        }
    }
}

@Composable
private fun ClipComposer(container: AppContainer, draft: MomentDraft, sender: VideoSender, video: VideoSender.Draft) {
    val context = LocalContext.current.applicationContext
    val videos = remember { VideoPreparer(context) }
    val text by draft.text.collectAsStateWithLifecycle()
    val audience by draft.audience.collectAsStateWithLifecycle()
    val busy = video.progress != null
    val choice by remember {
        container.store.observeContacts().map { MomentChoice(container.client.moments.people(), container.client.moments.groups()) }.flowOn(Dispatchers.IO)
    }.collectAsStateWithLifecycle(null)
    Box(Modifier.fillMaxWidth().height(260.dp), Alignment.Center) {
        val frame = video.frame
        if (frame == null) CircularProgressIndicator()
        else Box(Modifier.clip(RoundedCornerShape(20.dp))) {
            Image(frame.asImageBitmap(), stringResource(R.string.chats_video), contentScale = ContentScale.Fit)
            Text(
                durationText(video.to - video.from), Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Color.Black.copy(alpha = .6f), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                color = Color.White,
            )
        }
    }
    if (video.durationMillis > 0) {
        Filmstrip(videos, video, !busy, sender::select) { sender.draft.value?.let { sender.show(videos, it.from) } }
        Text(stringResource(R.string.video_part, durationText(video.from), durationText(video.to), durationText(video.to - video.from)), style = MaterialTheme.typography.bodySmall)
        if (video.durationMillis > video.max) Text(stringResource(R.string.moment_video_max), style = MaterialTheme.typography.bodySmall)
    }
    OutlinedTextField(
        text, { draft.text.value = shorten(it, Moments.MAX_TEXT) }, Modifier.fillMaxWidth().testTag("clipText"), enabled = !busy,
        label = { Text(stringResource(R.string.moment_text)) }, supportingText = { Text("${text.length}/${Moments.MAX_TEXT}") }, maxLines = 4,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
    )
    val people = choice ?: return
    val chosen = audience ?: return
    val count = people.count(chosen)
    var changing by rememberSaveable { mutableStateOf(false) }
    AudienceCard(people, chosen, !busy) { changing = !changing }
    if (changing || count == 0) AudiencePicker(people, chosen, !busy) { draft.audience.value = it }
    if (count == 0) Text(stringResource(R.string.moment_nobody), color = MaterialTheme.colorScheme.onSurfaceVariant)
    video.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    video.progress?.let {
        Text(stringResource(R.string.video_working))
        LinearProgressIndicator({ it / 100f }, Modifier.fillMaxWidth())
    }
    Button(
        {
            sender.send(videos) {
                container.client.moments.share(MomentMedia(MomentKind.CLIP, it.mp4, it.width, it.height, it.preview, it.durationMillis), text, chosen)
                // Wer inzwischen zurückgegangen ist, soll beim nächsten Mal nicht gleich bei „Meine Clips“ landen.
                currentCoroutineContext().ensureActive()
                draft.shared.value = true
            }
        },
        Modifier.fillMaxWidth().testTag("clipSubmit"), enabled = count > 0 && !busy && video.to > video.from,
    ) { Text(stringResource(R.string.moment_submit, count)) }
    Note(stringResource(R.string.clip_explain))
    Note(stringResource(R.string.clip_limits))
}

/** Ein paar Bilder aus dem Video. Der Rahmen zeigt, welcher Teil geteilt wird. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Filmstrip(videos: VideoPreparer, video: VideoSender.Draft, enabled: Boolean, onSelect: (Int, Int) -> Unit, onDone: () -> Unit) {
    val frames by produceState<List<Bitmap?>>(emptyList(), video.uri, video.durationMillis) {
        value = emptyList()
        repeat(FRAMES) { index ->
            val frame = try { videos.frame(video.uri, (video.durationMillis.toLong() * (2 * index + 1) / (2 * FRAMES)).toInt()) } catch (_: InvalidVideoException) { null }
            value += frame?.let { Bitmap.createScaledBitmap(it, (it.width * 160 / it.height).coerceAtLeast(1), 160, true) }
        }
    }
    val color = MaterialTheme.colorScheme.primary
    val length = video.durationMillis.toFloat()
    Box(Modifier.fillMaxWidth().height(STRIP + 8.dp), Alignment.Center) {
        Row(
            Modifier.padding(horizontal = THUMB / 2).fillMaxWidth().height(STRIP).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant).drawWithContent {
                drawContent()
                val from = size.width * video.from / length
                val to = size.width * video.to / length
                drawRect(Color.Black.copy(alpha = .6f), size = Size(from, size.height))
                drawRect(Color.Black.copy(alpha = .6f), Offset(to, 0f), Size((size.width - to).coerceAtLeast(0f), size.height))
                drawRoundRect(color, Offset(from, 0f), Size((to - from).coerceAtLeast(0f), size.height), CornerRadius(10.dp.toPx()), Stroke(3.dp.toPx()))
            },
        ) {
            for (index in 0 until FRAMES) Box(Modifier.weight(1f).fillMaxHeight()) {
                frames.getOrNull(index)?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
        val thumb = @Composable { Spacer(Modifier.width(THUMB).height(STRIP + 4.dp).background(if (enabled) color else MaterialTheme.colorScheme.outline, RoundedCornerShape(5.dp))) }
        RangeSlider(
            video.from.toFloat()..video.to.toFloat(), { onSelect(it.start.toInt(), it.endInclusive.toInt()) }, Modifier.fillMaxWidth().testTag("videoRange"), enabled = enabled,
            valueRange = 0f..length, onValueChangeFinished = onDone, startThumb = { thumb() }, endThumb = { thumb() }, track = { Spacer(Modifier.fillMaxWidth().height(STRIP)) },
        )
    }
}

@Composable
private fun AudienceCard(choice: MomentChoice, audience: MomentAudience, enabled: Boolean, onChange: () -> Unit) {
    val style = LocalStyle.current
    val title = when {
        audience.group != null -> choice.groups.firstOrNull { it.id == audience.group }?.name ?: stringResource(R.string.moment_group)
        audience.people != null -> stringResource(R.string.clip_people, choice.count(audience))
        else -> stringResource(R.string.moment_everyone, choice.people.size)
    }
    Row(
        Modifier.fillMaxWidth().then(if (style.glows) Modifier.glowCard(style) else Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(22.dp)))
            .clip(RoundedCornerShape(22.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onChange).testTag("clipAudience").heightIn(min = 56.dp).padding(14.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy((-10).dp)) { for (name in choice.names(audience).take(3)) Avatar(name, 30.dp) }
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.clip_hidden_never), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(stringResource(R.string.clip_change), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
    }
}
