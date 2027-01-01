package de.kumpelfunk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.moments.StoredMoment

private val SHAPE = RoundedCornerShape(18.dp)
private val SHADE = Color.Black.copy(alpha = .6f)

/** Auf der Startseite: eigene zuerst, dann die der Kumpels, darunter „Clip teilen“. Ohne Kontakte und ohne Clips steht hier nichts. */
@Composable
fun ClipsRow(container: AppContainer, contacts: Boolean, onPage: (String) -> Unit) {
    val now by remember { container.store.observeClips() }.collectWhileVisible()
    val known by container.client.moments.clipsAvailable.collectAsStateWithLifecycle()
    val clips = now ?: return
    val order = remember(clips) { clipOrder(clips.others) }
    Column(Modifier.testTag("clipsRow"), Arrangement.spacedBy(8.dp)) {
        if (clips.all.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(stringResource(R.string.clips), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                if (order.isNotEmpty()) TextButton({ onPage(CLIPS + order.first().key) }) { Text(stringResource(R.string.clips_all)) }
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                clips.own.maxByOrNull { it.expiresAt }?.let { newest ->
                    item("own") { Tile(newest, stringResource(R.string.clips_own), stringResource(R.string.clips_own), fresh = false, Modifier.testTag("ownClips")) { onPage(MY_CLIPS) } }
                }
                items(order, key = { it.key }) { clip ->
                    val name = displayName(clip.owner)
                    Tile(clip, name, stringResource(if (clip.seen) R.string.clip_tile_seen else R.string.clip_tile_new, name), !clip.seen, Modifier.testTag("clip/${clip.id}")) { onPage(CLIPS + clip.key) }
                }
            }
        }
        if (known && contacts) Row(
            Modifier.padding(horizontal = 12.dp).fillMaxWidth().glowCard(LocalStyle.current).clip(RoundedCornerShape(22.dp)).clickable(role = Role.Button) { onPage(CLIP_NEW) }
                .testTag("shareClip").padding(12.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Box(Modifier.size(42.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) { Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.onPrimary) }
            Column {
                Text(stringResource(R.string.clip_share), fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.clip_share_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Tile(clip: StoredMoment, name: String, spoken: String, fresh: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val edge = if (fresh) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier.width(108.dp).height(172.dp).then(if (fresh) Modifier.glowEdge(edge, 18.dp) else Modifier).clip(SHAPE).background(Color.Black).border(if (fresh) 2.dp else 1.dp, edge, SHAPE)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = spoken },
    ) {
        Preview(clip, Modifier.fillMaxSize(), ContentScale.Crop)
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().background(SHADE).padding(6.dp).clearAndSetSemantics { }, Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            Avatar(clip.owner, 22.dp)
            Text(name, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Für die Stile ohne Startseite: eine Zeile über der Chatliste. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClipsLine(container: AppContainer, contacts: Boolean, onPage: (String) -> Unit) {
    val now by remember { container.store.observeClips() }.collectWhileVisible()
    val known by container.client.moments.clipsAvailable.collectAsStateWithLifecycle()
    val clips = now ?: return
    val share = known && contacts
    if (clips.all.isEmpty() && !share) return
    val order = remember(clips) { clipOrder(clips.others) }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("clipsRow"), Arrangement.spacedBy(4.dp)) {
        if (order.isNotEmpty()) TextButton({ onPage(CLIPS + order.first().key) }, Modifier.heightIn(min = 48.dp).testTag("openClips")) {
            Icon(painterResource(R.drawable.ic_videocam), null)
            val fresh = order.count { !it.seen }
            Text(stringResource(R.string.clips) + if (fresh > 0) " · " + stringResource(R.string.home_fresh, fresh) else "", Modifier.padding(start = 8.dp))
        }
        if (clips.own.isNotEmpty()) TextButton({ onPage(MY_CLIPS) }, Modifier.heightIn(min = 48.dp).testTag("ownClips")) { Text(stringResource(R.string.clips_own)) }
        if (share) TextButton({ onPage(CLIP_NEW) }, Modifier.heightIn(min = 48.dp).testTag("shareClip")) {
            Icon(Icons.Default.Add, null)
            Text(stringResource(R.string.clip_share), Modifier.padding(start = 8.dp))
        }
    }
}
