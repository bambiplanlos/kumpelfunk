package de.kumpelfunk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.client.ConnectionState

@Composable
fun GlowTitle() = Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(painterResource(R.drawable.ic_hammers), null, tint = MaterialTheme.colorScheme.primary)
    Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Glocke und eigenes Bild, oben rechts auf jeder Hauptseite der leuchtenden Stile. Hinter dem Bild liegen die Einstellungen. */
@Composable
fun GlowActions(container: AppContainer, onPage: (String) -> Unit) {
    val news by remember { container.observeNews() }.collectAsStateWithLifecycle(emptyList())
    val fresh = news.any { it.fresh }
    Box {
        IconButton({ onPage(NEWS) }, Modifier.testTag("bell")) {
            Icon(Icons.Default.Notifications, stringResource(if (fresh) R.string.news_open_fresh else R.string.news_title))
        }
        if (fresh) Box(Modifier.align(Alignment.TopEnd).padding(9.dp).size(10.dp).background(MaterialTheme.colorScheme.error, CircleShape).testTag("bellDot"))
    }
    val sharing by remember { container.store.observeStatusSharing() }.collectAsStateWithLifecycle(false)
    val connection by container.client.connection.collectAsStateWithLifecycle()
    val spoken = stringResource(R.string.settings_title)
    Box(
        Modifier.clip(CircleShape).clickable(role = Role.Button) { onPage(SETTINGS) }.semantics { contentDescription = spoken }
            .testTag("ownPicture").padding(6.dp),
    ) {
        Avatar(ownUsername(container), 38.dp)
        // Nur wenn andere das „online“ auch wirklich sehen.
        if (sharing && connection == ConnectionState.ONLINE) Box(
            Modifier.align(Alignment.BottomEnd).background(MaterialTheme.colorScheme.background, CircleShape).padding(2.dp)
                .size(10.dp).background(Color(0xFF2ED573), CircleShape).testTag("ownDot"),
        )
    }
}
