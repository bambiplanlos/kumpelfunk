package de.kumpelfunk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.glows
import de.kumpelfunk.app.data.monthGrid
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Alle Treffen ab heute, Kumpels und Gruppen streng getrennt. Was hier stehen darf, sagt [de.kumpelfunk.app.data.calendarNow]. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CalendarScreen(
    container: AppContainer, bottomBar: @Composable () -> Unit, onPage: (String) -> Unit, onNew: () -> Unit, onOpen: (String) -> Unit, onBack: () -> Unit,
) {
    val glows = LocalStyle.current.glows
    val calendar by remember { container.observeCalendar() }.collectWhileVisible()
    val news by remember { container.observeNews() }.collectWhileVisible()
    var groups by rememberSaveable { mutableStateOf(false) }
    val kept = rememberSaveableStateHolder()
    MainScaffold(
        topBar = {
            GrowingTopBar(
                { if (glows) GlowTitle() else Text(stringResource(R.string.calendar_title), fontWeight = FontWeight.Bold) },
                navigationIcon = { if (!glows) BackButton(onBack) },
                actions = { if (glows) GlowActions(container, onPage) },
                colors = mainTopBarColors(),
            )
        },
        // In den anderen Stilen ist es eine Seite hinter der Chatliste.
        bottomBar = { if (glows) bottomBar() },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ConnectionBanner(container)
            val now = calendar ?: return@Column
            kept.SaveableStateProvider("calendar") {
                Column(Modifier.verticalScroll(rememberScrollState()).testTag("calendar").padding(16.dp), Arrangement.spacedBy(12.dp)) {
                    FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                        if (glows) Text(
                            stringResource(R.string.calendar_title), Modifier.align(Alignment.CenterVertically).semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        )
                        OutlinedButton(onNew, Modifier.testTag("newMeeting")) { Text("+ " + stringResource(R.string.meeting_new)) }
                    }
                    AreaTabs(groups, now.friends.count { it.open }, now.groups.count { it.open }) { groups = it }
                    val plans = if (groups) now.groups else now.friends
                    val (open, next) = plans.partition { it.open }
                    if (open.isNotEmpty()) Section(stringResource(R.string.calendar_open)) {
                        for (plan in open) PlanCard(container, plan) { onOpen(plan.chat) }
                    }
                    Month(plans.map { it.day(ZoneId.systemDefault()) }.toSet())
                    if (glows) news?.firstOrNull { it.fresh }?.let { NewsRow(it, Modifier.testTag("newsHint")) { onPage(NEWS) } }
                    if (next.isNotEmpty()) Section(stringResource(R.string.calendar_next)) {
                        for (plan in next) PlanCard(container, plan) { onOpen(plan.chat) }
                    }
                    if (plans.isEmpty()) Hint(stringResource(if (groups) R.string.calendar_empty_groups else R.string.calendar_empty_friends))
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) = Group {
    Column(Modifier.padding(14.dp), Arrangement.spacedBy(10.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

/** Zurückblättern geht nicht, denn Vergangenes steht nur noch im Chat. */
@Composable
private fun Month(marked: Set<LocalDate>) = Group {
    val today = LocalDate.now()
    var ahead by rememberSaveable { mutableIntStateOf(0) }
    val month = YearMonth.from(today).plusMonths(ahead.toLong())
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(14.dp).testTag("month")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                month.format(DateTimeFormatter.ofPattern("LLLL yyyy", Locale.GERMAN)), Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            IconButton({ ahead-- }, enabled = ahead > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.month_before)) }
            IconButton({ ahead++ }, enabled = ahead < 24) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.month_after)) }
        }
        Row {
            for (day in DayOfWeek.entries) Text(
                day.getDisplayName(TextStyle.SHORT, Locale.GERMAN).removeSuffix("."), Modifier.weight(1f).clearAndSetSemantics {}, colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1,
            )
        }
        val meeting = stringResource(R.string.month_marked)
        for (week in monthGrid(month, DayOfWeek.MONDAY).chunked(7)) Row {
            for (day in week) {
                if (day == null) {
                    Box(Modifier.weight(1f))
                    continue
                }
                val on = day in marked
                val spoken = day.format(DateTimeFormatter.ofPattern("d. MMMM", Locale.GERMAN)) + if (on) ", $meeting" else ""
                Box(
                    Modifier.weight(1f).padding(2.dp).background(if (on) colors.primary else Color.Transparent, CircleShape)
                        .border(1.dp, if (day == today) colors.primary else Color.Transparent, CircleShape)
                        .clearAndSetSemantics { contentDescription = spoken; if (on) testTag = "marked/$day" }.padding(vertical = 6.dp),
                    Alignment.Center,
                ) {
                    Text(
                        "${day.dayOfMonth}", color = if (on) colors.onPrimary else if (day < today) colors.onSurfaceVariant else colors.onSurface,
                        fontWeight = if (on) FontWeight.Bold else null, style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false,
                    )
                }
            }
        }
    }
}
