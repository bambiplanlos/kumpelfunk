package de.kumpelfunk.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.Sticker

private const val PICTURE_RATIO = 432f / 483f

/** Die Auswahl unter dem Eingabefeld. [recent] ist null, solange es noch nicht gelesen ist. */
@Composable
fun StickerPanel(recent: List<Sticker>?, onPick: (Sticker) -> Unit, modifier: Modifier = Modifier) {
    // Solange die Auswahl offen ist, rückt nichts. Sonst läge beim nächsten Tippen ein anderer Sticker unter dem Finger.
    var first by remember { mutableStateOf(recent) }
    if (first == null && recent != null) first = recent
    LazyVerticalGrid(
        GridCells.Adaptive(76.dp),
        modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * .45f).dp).testTag("stickers"),
        contentPadding = PaddingValues(vertical = 4.dp),
    ) {
        first?.takeIf { it.isNotEmpty() }?.let {
            title(R.string.sticker_recent)
            items(it, key = { sticker -> "recent/${sticker.id}" }) { sticker -> Cell(sticker, "recent/${sticker.id}", onPick) }
        }
        title(R.string.sticker_pack)
        items(Sticker.entries, key = { it.id }) { Cell(it, "sticker/${it.id}", onPick) }
    }
}

private fun LazyGridScope.title(text: Int) = item(span = { GridItemSpan(maxLineSpan) }) {
    Text(
        stringResource(text), Modifier.padding(horizontal = 8.dp, vertical = 4.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
private fun Cell(sticker: Sticker, tag: String, onPick: (Sticker) -> Unit) {
    val label = stringResource(R.string.sticker_send, stringResource(sticker.title))
    Box(Modifier.testTag(tag).clickable(role = Role.Button) { onPick(sticker) }.semantics { contentDescription = label }.padding(4.dp)) {
        Image(painterResource(sticker.picture), null, Modifier.fillMaxWidth().aspectRatio(PICTURE_RATIO))
    }
}

/** Ein Sticker im Chat. */
@Composable
fun StickerPicture(sticker: Sticker, modifier: Modifier = Modifier) =
    Image(painterResource(sticker.picture), stickerText(LocalContext.current, sticker), modifier.aspectRatio(PICTURE_RATIO))
