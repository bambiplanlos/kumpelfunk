package de.kumpelfunk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.AppStyle

/** Die schwebende Leiste der leuchtenden Stile. „Moment teilen“ geht wie sonst nur mit Kontakten und passendem Server. */
@Composable
fun GlowBar(container: AppContainer, selected: String, onSelect: (String) -> Unit) = Box(
    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), Alignment.Center,
) {
    val style = LocalStyle.current
    val glow = glowColors(style)
    val contacts by remember { container.store.observeContacts() }.collectAsStateWithLifecycle(emptyList())
    val moments by container.client.moments.available.collectAsStateWithLifecycle()
    Row(
        Modifier.widthIn(max = 480.dp).fillMaxWidth().then(if (style == AppStyle.NEON) Modifier.glowEdge(glow.cardEdge, 32.dp) else Modifier)
            .background(glow.bar, CircleShape).border(1.dp, glow.cardEdge, CircleShape).selectableGroup().padding(horizontal = 6.dp, vertical = 6.dp),
        Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        for ((route, label, icon) in listOf(
            Triple(START, R.string.tab_start, rememberVectorPainter(Icons.Default.Home)),
            Triple(CHATS, R.string.tab_chats, painterResource(R.drawable.ic_chat)),
            Triple(MOMENT, R.string.moment_share, rememberVectorPainter(Icons.Default.AddCircle)),
            Triple(CALENDAR, R.string.calendar_title, rememberVectorPainter(Icons.Default.DateRange)),
            Triple(CONTACTS, R.string.tab_contacts, rememberVectorPainter(Icons.Default.Person)),
        )) {
            val on = route == selected
            val enabled = route != MOMENT || moments && contacts.isNotEmpty()
            Box(
                Modifier.size(50.dp).clip(CircleShape).background(if (on) glow.selected else Color.Transparent)
                    .selectable(on, enabled, if (route == MOMENT) Role.Button else Role.Tab) { onSelect(route) }.testTag("tab/$route"),
                Alignment.Center,
            ) {
                val ink = if (on) glow.onSelected else MaterialTheme.colorScheme.onSurface
                Icon(icon, stringResource(label), tint = if (enabled) ink else ink.copy(alpha = .38f))
            }
        }
    }
}
