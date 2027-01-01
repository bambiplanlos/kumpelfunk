package de.kumpelfunk.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.HomeNow

/** Die erste Seite der leuchtenden Stile. Wer hier erscheinen darf, entscheidet allein [de.kumpelfunk.app.data.homeNow]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    container: AppContainer, bottomBar: @Composable () -> Unit, onPage: (String) -> Unit, onBackup: () -> Unit,
    onShowCode: () -> Unit, onScan: () -> Unit, onInvite: () -> Unit, onOpen: (String) -> Unit,
) {
    val home by remember { container.store.observeHome() }.collectWhileVisible()
    val calendar by remember { container.observeCalendar() }.collectWhileVisible()
    val waiting by remember { container.store.observeRequests() }.collectWhileVisible()
    val statuses by container.client.statuses.collectAsStateWithLifecycle()
    val me = ownUsername(container)
    // Der Inhalt verschwindet, solange die App nicht zu sehen ist. Rollstelle, offener Moment und angefangene Antwort bleiben so.
    val kept = rememberSaveableStateHolder()
    MainScaffold(
        topBar = {
            GrowingTopBar(
                { GlowTitle() },
                actions = { GlowActions(container, onPage) },
                colors = mainTopBarColors(),
            )
        },
        bottomBar = bottomBar,
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ConnectionBanner(container)
            // Erst wenn beides geladen ist, sonst blitzte kurz das Startbild auf.
            val now = home ?: return@Column
            val requests = waiting ?: return@Column
            kept.SaveableStateProvider("home") { Column(Modifier.verticalScroll(rememberScrollState()).testTag("home").padding(top = 8.dp, bottom = 12.dp)) {
                QuietCard(container)
                PushBlockedCard(container)
                BackupReminderCard(container, onBackup)
                for (request in requests) RequestCard(container, request)
                /** Wessen Momente gerade offen sind. */
                var tour by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
                if (now.friends == 0 && now.recent.isEmpty()) {
                    LaunchedEffect(Unit) { tour = null }
                    if (requests.isEmpty()) StartPicture(onShowCode, onScan, onInvite)
                    return@SaveableStateProvider
                }
                TopCards(container, now, me, tour, { tour = it }, onPage)
                Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) { Orbit(me, now.orbit, paused = tour != null, onOpen) }
                ClipsRow(container, contacts = now.friends > 0, onPage)
                // Kommt nichts mehr, stehen dort wie sonst die letzten Chats.
                val next = calendar?.all.orEmpty().filter { it.meeting.at > System.currentTimeMillis() }.take(2)
                if (next.isNotEmpty()) {
                    Heading(R.string.home_next) { onPage(CALENDAR) }
                    Column(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) { for (plan in next) PlanCard(container, plan) { onOpen(plan.chat) } }
                } else if (calendar != null && now.recent.isNotEmpty()) {
                    Heading(R.string.home_recent) { onPage(CHATS) }
                    for (recent in now.recent) ChatRow(recent.chat, statusFor(recent.chat, statuses), recent.concealed) { onOpen(recent.chat.username) }
                }
            } }
        }
    }
}

@Composable
private fun Heading(title: Int, onAll: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically,
) {
    Text(stringResource(title), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    TextButton(onAll) { Text(stringResource(R.string.home_all)) }
}

@Composable
private fun TopCards(container: AppContainer, home: HomeNow, me: String, tour: ArrayList<String>?, onTour: (ArrayList<String>?) -> Unit, onPage: (String) -> Unit) {
    val now by remember { container.store.observeMoments() }.collectWhileVisible()
    tour?.let { MomentViewer(container, now, it, me) { onTour(null) } }
    val fresh = remember(now) { momentCircles(now?.others.orEmpty()).filter { it.fresh } }
    val names = fresh.map { displayName(it.owner) }.joinToString()
    val friends = @Composable { modifier: Modifier ->
        TopCard(R.string.home_friends, modifier.testTag("friends"), { onPage(CONTACTS) }) {
            Text("${home.friends}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (home.fresh > 0) Text(stringResource(R.string.home_fresh, home.fresh), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
        }
    }
    val moments = @Composable { modifier: Modifier ->
        TopCard(R.string.home_moments, modifier.testTag("freshMoments"), if (fresh.isEmpty()) null else ({ onTour(ArrayList(fresh.map { it.owner })) })) {
            // Solange noch gelesen wird, bleibt es leer, sonst stünde dort kurz etwas Falsches.
            if (fresh.isEmpty()) Text(if (now == null) "" else stringResource(R.string.home_moments_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else Row(Modifier.semantics { contentDescription = names }, horizontalArrangement = Arrangement.spacedBy((-8).dp), verticalAlignment = Alignment.CenterVertically) {
                for (circle in fresh.take(3)) Avatar(circle.owner, 32.dp, ring = MaterialTheme.colorScheme.onSurface)
                if (fresh.size > 3) Text(stringResource(R.string.home_more, fresh.size - 3), Modifier.padding(start = 14.dp), fontWeight = FontWeight.Bold)
            }
        }
    }
    // Bei großer Schrift passen die Karten nicht mehr nebeneinander.
    if (LocalDensity.current.fontScale >= 1.3f) Column(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(10.dp)) {
        friends(Modifier.fillMaxWidth())
        moments(Modifier.fillMaxWidth())
    } else Row(Modifier.padding(horizontal = 12.dp).height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) {
        friends(Modifier.weight(1f).fillMaxHeight())
        moments(Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun TopCard(title: Int, modifier: Modifier, onClick: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.glowCard(LocalStyle.current).clip(RoundedCornerShape(22.dp))
        .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)).padding(14.dp),
    Arrangement.spacedBy(6.dp),
) {
    Text(stringResource(title), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    content()
}
