package de.kumpelfunk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.moments.MomentState
import de.kumpelfunk.core.moments.StoredMoment

private val HEIGHT = 230.dp
private val SHAPE = RoundedCornerShape(20.dp)

@Composable
fun MyClipsScreen(container: AppContainer, onBack: () -> Unit, onOpen: (String) -> Unit, onNew: () -> Unit) = Scaffold(
    topBar = { PageBar(stringResource(R.string.clips_own), onBack) }, containerColor = if (LocalBackdrop.current) Color.Transparent else MaterialTheme.colorScheme.background,
) { padding ->
    val now by remember { container.store.observeClips() }.collectWhileVisible()
    val known by container.client.moments.clipsAvailable.collectAsStateWithLifecycle()
    val clips = now?.own?.sortedByDescending { it.expiresAt } ?: return@Scaffold
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val task = viewModel<TaskViewModel>(key = "clipDelete")
    val state by task.state.collectAsStateWithLifecycle()
    deleting?.let { id ->
        if (clips.any { it.id == id }) ConfirmDialog(
            stringResource(R.string.clip_delete_question), stringResource(R.string.clip_delete_explain), R.string.delete, { deleting = null },
        ) { task.start { container.client.moments.delete(id); "" } }
    }
    state.error?.let { Problem(stringResource(it), task::reset) }
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), Modifier.padding(padding).fillMaxSize().testTag("myClips"), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (clips.isEmpty()) item("empty", { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.clips_own_empty)) }
        items(clips, key = { it.id }) { clip -> OwnTile(clip, { onOpen(clip.id) }) { deleting = clip.id } }
        if (known) item("new") { NewTile(onNew) }
        item("hint", { GridItemSpan(maxLineSpan) }) { Note(stringResource(R.string.clips_own_hint)) }
    }
}

@Composable
private fun OwnTile(clip: StoredMoment, onOpen: () -> Unit, onDelete: () -> Unit) = Box(
    Modifier.height(HEIGHT).clip(SHAPE).background(Color.Black).border(1.dp, MaterialTheme.colorScheme.outlineVariant, SHAPE),
) {
    val left = clipLeftText(clip)
    val title = clip.content.text.ifEmpty { left }
    val spoken = stringResource(R.string.clip_own_spoken, title)
    Box(Modifier.fillMaxSize().testTag("myClip/${clip.id}").clickable(role = Role.Button, onClick = onOpen).semantics { contentDescription = spoken }) { Preview(clip, Modifier.fillMaxSize(), ContentScale.Crop) }
    Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color.Black.copy(alpha = .65f)).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            if (clip.content.text.isNotEmpty()) Text(clip.content.text, Modifier.clearAndSetSemantics { }, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(left, color = Color.White, style = MaterialTheme.typography.bodySmall)
            ownClipProblem(clip.state)?.let { Text(stringResource(it), color = Color.White, style = MaterialTheme.typography.bodySmall) }
        }
        val delete = stringResource(R.string.clip_delete_spoken, title)
        IconButton(onDelete, Modifier.testTag("deleteClip/${clip.id}")) { Icon(Icons.Default.Delete, delete, tint = Color.White) }
    }
}

/** Nur was noch nicht so ist, wie es sein soll. */
internal fun ownClipProblem(state: MomentState): Int? = when (state) {
    MomentState.SHARING -> R.string.moment_state_sharing
    MomentState.FAILED -> R.string.moment_state_failed
    MomentState.NO_ROOM -> R.string.clip_server_full
    else -> null
}

@Composable
private fun NewTile(onNew: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    Column(
        Modifier.height(HEIGHT).clip(SHAPE).clickable(role = Role.Button, onClick = onNew).testTag("newClip").drawBehind {
            drawRoundRect(color, cornerRadius = CornerRadius(20.dp.toPx()), style = Stroke(1.5.dp.toPx() * 2, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))))
        }.padding(12.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.Add, null, tint = color)
        Text(stringResource(R.string.clip_new), Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    }
}
