package de.kumpelfunk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.News
import de.kumpelfunk.app.data.NewsKind
import de.kumpelfunk.core.store.Group as ChatGroup

/** Was in den letzten Tagen war. Beim Ansehen merkt sich das Handy nur die Uhrzeit, und niemand erfährt davon. */
@Composable
fun NewsScreen(container: AppContainer, onBack: () -> Unit, onPage: (String) -> Unit, onOpen: (String) -> Unit) {
    val news by remember { container.observeNews() }.collectWhileVisible()
    // Solange die Seite offen ist, bleibt Neues unter „Neu“ stehen.
    val before by rememberSaveable { mutableStateOf(container.settings.newsLooked.value.coerceAtMost(System.currentTimeMillis())) }
    // Das Merken selbst bringt eine neue Liste. Nur wenn etwas anderes darin steht, ist es wieder ein Ansehen.
    val content = news?.map { Triple(it.kind, it.id, it.time) }
    LaunchedEffect(content) { if (content != null) container.settings.setNewsLooked(System.currentTimeMillis()) }
    val moments by remember { container.store.observeMoments() }.collectWhileVisible()
    var tour by rememberSaveable { mutableStateOf<String?>(null) }
    val me = ownUsername(container)
    tour?.let { MomentViewer(container, moments, listOf(it), me) { tour = null } }
    Scaffold(
        topBar = { PageBar(stringResource(R.string.news_title), onBack) },
        containerColor = if (LocalBackdrop.current) Color.Transparent else MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) { padding ->
        val list = news ?: return@Scaffold
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).testTag("news").padding(16.dp), Arrangement.spacedBy(16.dp)) {
            if (list.isEmpty()) Hint(stringResource(R.string.news_empty), stringResource(R.string.news_empty_hint))
            val (fresh, old) = list.partition { it.time == null || it.time > before }
            for ((title, part) in listOf(R.string.news_fresh to fresh, R.string.news_old to old)) if (part.isNotEmpty()) Group {
                Column(Modifier.padding(14.dp), Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    for (one in part) NewsRow(one, Modifier.testTag("news/${one.kind}/${one.id}")) {
                        when (one.kind) {
                            // Annehmen und ablehnen geht auf der Startseite.
                            NewsKind.REQUEST -> onPage(START)
                            NewsKind.MOMENT -> tour = one.chat
                            else -> onOpen(one.chat)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NewsRow(news: News, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (title, detail) = newsText(news)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHighest).clickable(role = Role.Button, onClick = onClick)
            .then(modifier).heightIn(min = 56.dp).padding(10.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        val person = news.by ?: news.chat.takeIf { ChatGroup.idOf(it) == null }
        Avatar(person ?: news.title, 42.dp, user = person)
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.onSurface, fontWeight = FontWeight.Bold)
            Text(detail, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun newsText(news: News): Pair<String, String> {
    val meeting = news.meeting
    val what = meeting?.title.orEmpty()
    val who = news.by?.let { displayName(it) } ?: news.title
    val time = news.time?.let { listTimeText(LocalContext.current, it, System.currentTimeMillis()) }.orEmpty()
    // Bei Gruppen steht immer dabei, welche es ist.
    val where = if (ChatGroup.idOf(news.chat) != null) stringResource(R.string.plan_group, news.title) else stringResource(R.string.news_from, who)
    val group = ChatGroup.idOf(news.chat) != null
    return when (news.kind) {
        NewsKind.REQUEST -> stringResource(R.string.news_request) to news.title
        NewsKind.MISSED_CALL -> stringResource(R.string.news_call) to "${news.title}, $time"
        NewsKind.MOMENT -> stringResource(R.string.news_moment, news.title) to time
        NewsKind.INVITATION -> stringResource(R.string.news_invitation, what) to where
        NewsKind.CHANGED -> stringResource(R.string.news_changed, what) to stringResource(R.string.news_changed_to, meetingWhen(meeting!!.at)) + if (group) "\n$where" else ""
        NewsKind.CANCELLED -> stringResource(R.string.news_cancelled, what) to where
        NewsKind.GOING -> stringResource(R.string.news_going, who) to what + if (group) "\n$where" else ""
        NewsKind.DECLINED -> stringResource(R.string.news_declined, who) to what + if (group) "\n$where" else ""
    }
}
