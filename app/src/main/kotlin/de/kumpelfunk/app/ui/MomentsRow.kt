package de.kumpelfunk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.glows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch

private val PICTURE = 44.dp
private val RING = 54.dp

/**
 * Über der Chatliste: teilen, eigene Momente, dann die der Kontakte. Ohne Momente nur eine schmale Zeile.
 * Ohne [contacts] bleibt nur, eigene anzusehen und zu löschen, etwa wenn der einzige Kontakt versteckt ist.
 */
@Composable
fun MomentsRow(container: AppContainer, contacts: Boolean, onShare: () -> Unit) {
    val now by remember { container.store.observeMoments() }.collectWhileVisible()
    val known by container.client.moments.available.collectAsStateWithLifecycle()
    val available = known && contacts
    val me = ownUsername(container)
    /** Wessen Momente gerade offen sind. */
    var tour by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    tour?.let { MomentViewer(container, now, it, me) { tour = null } }
    val moments = now ?: return
    if (moments.all.isEmpty()) {
        if (available) TextButton(onShare, Modifier.padding(horizontal = 8.dp).testTag("shareMoment")) {
            Icon(Icons.Default.Add, null)
            Text(stringResource(R.string.moment_share), Modifier.padding(start = 8.dp))
        }
        return
    }
    val circles = remember(moments) { momentCircles(moments.others) }
    val style = LocalStyle.current
    Row(
        (if (style.glows) Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth().glowCard(style) else Modifier)
            .horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(4.dp), Alignment.Top,
    ) {
        if (available) Circle(stringResource(R.string.moment_share), stringResource(R.string.moment_share), null, Modifier.testTag("shareMoment"), onShare) {
            Box(Modifier.size(PICTURE).clip(circleShape()).background(MaterialTheme.colorScheme.primaryContainer), Alignment.Center) {
                Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        if (moments.own.isNotEmpty()) Circle(
            stringResource(R.string.moment_own), stringResource(R.string.moment_own_view), MaterialTheme.colorScheme.outline,
            Modifier.testTag("ownMoments"), { tour = arrayListOf(me) },
        ) { Avatar(me, PICTURE) }
        for (circle in circles) {
            val name = displayName(circle.owner)
            Circle(
                name, stringResource(if (circle.fresh) R.string.moment_new else R.string.moment_seen, name),
                if (circle.fresh) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                Modifier.testTag("moments/${circle.owner}"), { tour = ArrayList(momentTour(circles, circle.owner)) },
            ) { Avatar(circle.owner, PICTURE) }
        }
    }
}

@Composable
private fun circleShape() = if (LocalStyle.current == AppStyle.COLORFUL) RoundedCornerShape(PICTURE * 0.39f) else CircleShape

@Composable
private fun Circle(name: String, spoken: String, ring: Color?, modifier: Modifier, onClick: () -> Unit, picture: @Composable () -> Unit) = Column(
    modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = spoken }
        .width(66.dp).padding(vertical = 4.dp),
    Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
) {
    val shape = if (LocalStyle.current == AppStyle.COLORFUL) RoundedCornerShape(RING * 0.39f) else CircleShape
    Box(Modifier.size(RING).then(if (ring == null) Modifier else Modifier.border(2.5.dp, ring, shape)), Alignment.Center) { picture() }
    Text(
        name, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
    )
}

/** Auf der Kontaktseite. Nur hier lassen sich ausgeblendete Momente wieder einblenden. */
@Composable
fun MuteMomentsRow(container: AppContainer, username: String) {
    val muted by remember { container.store.observeMutedMoments() }.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    val on = username in muted.orEmpty()
    ActionRow(
        painterResource(R.drawable.ic_status), stringResource(if (on) R.string.moment_unmute else R.string.moment_mute),
        stringResource(if (on) R.string.moment_unmute_hint else R.string.moment_mute_hint), enabled = muted != null,
        modifier = Modifier.testTag("muteMoments"),
    ) { scope.launch(Dispatchers.IO + NonCancellable) { container.client.moments.mute(username, !on) } }
}
