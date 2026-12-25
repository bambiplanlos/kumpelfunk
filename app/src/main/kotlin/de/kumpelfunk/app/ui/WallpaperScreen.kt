package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.TextSize
import de.kumpelfunk.app.data.Wallpaper
import de.kumpelfunk.app.data.Wallpapers
import de.kumpelfunk.app.images.ImagePreparer
import de.kumpelfunk.app.images.decodeForDisplay
import kotlin.math.roundToInt

/** Die noch nicht übernommene Auswahl. Überlebt das Drehen des Handys. */
class WallpaperDraft : ViewModel() {
    var choice by mutableStateOf<Wallpaper?>(null)
    /** „Wie bei allen Chats“ gewählt. */
    var common by mutableStateOf(false)
    var jpeg: ByteArray? = null
    var photo by mutableStateOf<Bitmap?>(null)

    fun reset() {
        choice = null
        common = false
        jpeg = null
        photo = null
    }
}

private val NAMES = listOf(
    ChatBackground.PLAIN to R.string.background_plain, ChatBackground.TINT to R.string.background_tint,
    ChatBackground.DOTS to R.string.background_dots, ChatBackground.LINES to R.string.background_lines,
    ChatBackground.MINE to R.string.background_mine,
    ChatBackground.HEAPS to R.string.background_heaps,
    ChatBackground.GALLERY to R.string.background_gallery,
    ChatBackground.SEAM_FISH to R.string.background_seam_fish,
    ChatBackground.SMELTER to R.string.background_smelter,
    ChatBackground.MINE_TRAIN to R.string.background_mine_train,
    ChatBackground.HAMMERS to R.string.background_hammers,
    ChatBackground.FOREST to R.string.background_forest,
    ChatBackground.LAKE to R.string.background_lake, ChatBackground.MOUNTAINS to R.string.background_mountains,
    ChatBackground.STARS to R.string.background_stars, ChatBackground.WAVES to R.string.background_waves,
    ChatBackground.PHOTO to R.string.background_photo,
)

fun wallpaperName(background: ChatBackground): Int = NAMES.first { it.first == background }.second

/** Ohne [chat] für alle Chats, mit [Wallpapers.APP] für die Hauptseiten. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WallpaperScreen(container: AppContainer, chat: String?, onDone: () -> Unit) {
    val app = chat == Wallpapers.APP
    // Hinter Listen steht mehr Text als in einem Chat, deshalb wirkt ein Foto dort schwächer.
    val newPhoto = Wallpaper(ChatBackground.PHOTO, dim = if (app) 65 else 20)
    val draft = viewModel<WallpaperDraft>(key = "wallpaper/$chat")
    val saved by container.wallpapers.chosen.collectAsStateWithLifecycle()
    val textSize by container.settings.textSize.collectAsStateWithLifecycle()
    val task = viewModel<TaskViewModel>(key = "wallpaper-task/$chat")
    val state by task.state.collectAsStateWithLifecycle()
    val leave = {
        draft.reset()
        task.reset()
        onDone()
    }
    BackHandler(onBack = leave)
    LaunchedEffect(state.result) { if (state.result == "saved") leave() }

    val common = draft.common || draft.choice == null && chat != null && !app && saved[chat] == null
    val wallpaper = if (draft.common) container.wallpapers.of(null, saved) else draft.choice ?: container.wallpapers.of(chat, saved)
    val stored = wallpaperPhoto(container, wallpaper)
    val photo = if (draft.photo != null && !draft.common && wallpaper.photo == null) draft.photo else stored
    val resolver = LocalContext.current.applicationContext.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        container.door.onPicked()
        if (uri != null) task.start {
            val jpeg = ImagePreparer(resolver).prepare(uri).jpeg
            draft.photo = decodeForDisplay(jpeg, Wallpapers.MAX_SIDE)
            draft.jpeg = jpeg
            draft.choice = newPhoto
            draft.common = false
            ""
        }
    }
    fun pick() {
        container.door.onPick()
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    fun choose(choice: Wallpaper) { draft.choice = choice; draft.common = false }

    Scaffold(topBar = {
        PageBar(stringResource(if (app) R.string.app_background else R.string.chat_background), leave)
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(bottom = 16.dp), Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth().testTag("wallpaper/" + wallpaper.background)) {
                if (app) {
                    if (wallpaper.background != ChatBackground.PLAIN) AppBackdrop(wallpaper, photo, Modifier.matchParentSize())
                    ExampleList()
                } else {
                    ChatBackdrop(wallpaper, photo, Modifier.matchParentSize())
                    Example(textSize, Modifier.align(Alignment.BottomCenter))
                }
            }
            if (wallpaper.background == ChatBackground.PHOTO && !common) {
                Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    val label = stringResource(if (app) R.string.background_fade else R.string.background_dim)
                    Text(label)
                    Slider(
                        wallpaper.dim.toFloat(), { choose(wallpaper.copy(dim = it.roundToInt())) },
                        Modifier.weight(1f).testTag("dim").semantics { contentDescription = label }, valueRange = (if (app) 40f else 0f)..Wallpapers.MAX_DIM.toFloat(),
                    )
                }
                TextButton(
                    { pick() },
                    Modifier.align(Alignment.CenterHorizontally), enabled = !state.busy,
                ) { Text(stringResource(R.string.background_other_photo)) }
            }
            LazyRow(Modifier.selectableGroup().testTag("choices"), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (chat != null && !app) item {
                    val all = container.wallpapers.of(null, saved)
                    Tile(stringResource(R.string.background_common), common, { draft.common = true }) {
                        ChatBackdrop(all, wallpaperPhoto(container, all), Modifier.matchParentSize())
                    }
                }
                items(listOf(ChatBackground.PHOTO) + ChatBackground.entries.minus(ChatBackground.PHOTO)) { background ->
                    val isPhoto = background == ChatBackground.PHOTO
                    val own = saved[chat ?: Wallpapers.ALL]?.takeIf { it.background == ChatBackground.PHOTO }
                    Tile(stringResource(wallpaperName(background)), !common && wallpaper.background == background, {
                        when {
                            !isPhoto -> choose(Wallpaper(background))
                            wallpaper.background == ChatBackground.PHOTO && !common -> Unit
                            draft.photo != null -> choose(newPhoto)
                            own != null -> choose(own)
                            else -> pick()
                        }
                    }) {
                        val picture = if (!isPhoto) null else draft.photo ?: own?.let { wallpaperPhoto(container, it) }
                        ChatBackdrop(Wallpaper(background), picture, Modifier.matchParentSize())
                        if (isPhoto && picture == null) Icon(Icons.Default.Add, null, Modifier.align(Alignment.Center))
                    }
                }
            }
            state.error?.let { Text(stringResource(it), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
            Button(
                {
                    val jpeg = draft.jpeg.takeIf { wallpaper.background == ChatBackground.PHOTO && wallpaper.photo == null }
                    val choice = wallpaper.takeUnless { common || app && it.background == ChatBackground.PLAIN }
                    task.start { container.wallpapers.set(chat, choice, jpeg); "saved" }
                },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp), enabled = !state.busy && (draft.choice != null || draft.common),
            ) { Text(stringResource(R.string.background_apply)) }
        }
    }
}

/** Erfundene Chats, um die Lesbarkeit zu beurteilen. */
@Composable
private fun ExampleList() = MaterialTheme(onBackdrop(MaterialTheme.colorScheme)) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        for ((name, text) in listOf(R.string.example_name_1 to R.string.example_text_1, R.string.example_name_2 to R.string.example_text_2)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Avatar(stringResource(name), user = null)
                Column {
                    Text(stringResource(name), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun Example(size: TextSize, modifier: Modifier) = Column(modifier.fillMaxWidth().padding(12.dp), Arrangement.spacedBy(6.dp)) {
    val colors = MaterialTheme.colorScheme
    Text(
        stringResource(R.string.background_example),
        Modifier.clip(RoundedCornerShape(16.dp, 16.dp, 16.dp, 5.dp)).background(incomingBubble(colors)).padding(horizontal = 12.dp, vertical = 8.dp),
        color = colors.onSurface, style = messageStyle(size),
    )
    Text(
        stringResource(R.string.appearance_preview),
        Modifier.align(Alignment.End).clip(RoundedCornerShape(16.dp, 16.dp, 5.dp, 16.dp)).background(styleColors().outgoing)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        color = styleColors().onOutgoing, style = messageStyle(size),
    )
}

@Composable
private fun Tile(name: String, selected: Boolean, onClick: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.width(76.dp).selectable(selected, role = Role.RadioButton, onClick = onClick),
        Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(.62f).clip(shape)
                .border(if (selected) 3.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant, shape)
                .padding(if (selected) 3.dp else 1.dp),
            content = content,
        )
        Text(name, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 2)
    }
}
