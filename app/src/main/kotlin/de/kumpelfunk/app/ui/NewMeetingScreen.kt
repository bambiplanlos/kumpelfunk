package de.kumpelfunk.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.content.MeetingSign
import de.kumpelfunk.core.meetings.MAX_MEETING_PLACE
import de.kumpelfunk.core.meetings.MAX_MEETING_TITLE
import de.kumpelfunk.core.store.GroupStatus
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import de.kumpelfunk.core.store.Group as ChatGroup

/** Mit [chat] steht schon fest, mit wem. Mit [id] wird das eigene Treffen geändert. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewMeetingScreen(container: AppContainer, chat: String?, id: String?, onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    var title by rememberSaveable { mutableStateOf("") }
    var place by rememberSaveable { mutableStateOf("") }
    var sign by rememberSaveable { mutableStateOf(MeetingSign.OTHER) }
    var day by rememberSaveable { mutableLongStateOf(LocalDate.now().plusDays(1).toEpochDay() * DAY_MILLIS) }
    var minutes by rememberSaveable { mutableIntStateOf(18 * 60) }
    var target by rememberSaveable { mutableStateOf(chat) }
    var groups by rememberSaveable { mutableStateOf(false) }
    var loaded by rememberSaveable { mutableStateOf(id == null) }
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    if (!loaded) LaunchedEffect(Unit) {
        val old = withContext(Dispatchers.IO) { container.store.messages(chat!!).firstOrNull { it.outgoing && it.id == id }?.content as? Content.Text }?.meeting
        if (old == null) return@LaunchedEffect onBack()
        title = old.title; place = old.place; sign = old.sign; day = pickedDay(old.at)
        minutes = java.time.Instant.ofEpochMilli(old.at).atZone(java.time.ZoneId.systemDefault()).toLocalTime().toSecondOfDay() / 60
        loaded = true
    }
    // Der Vorgang gehört zu dieser Seite. Beim nächsten Treffen fängt er neu an.
    val task = viewModel<TaskViewModel>(key = "newMeeting")
    val state by task.state.collectAsStateWithLifecycle()
    var entered by rememberSaveable { mutableStateOf(false) }
    if (!entered) LaunchedEffect(Unit) {
        // Vom letzten Treffen kann noch ein Fehler dastehen oder ein Speichern laufen, das sonst diese Seite schlösse.
        task.cancel()
        entered = true
    }
    LaunchedEffect(state.result, entered) {
        if (entered && state.result != null) {
            task.reset()
            onDone()
        }
    }
    val at = meetingAt(day, LocalTime.of(minutes / 60, minutes % 60))
    val over = at <= System.currentTimeMillis()
    Scaffold(
        topBar = { PageBar(stringResource(if (id == null) R.string.meeting_new else R.string.meeting_change_title), onBack) },
        containerColor = if (LocalBackdrop.current) Color.Transparent else MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) { padding ->
        if (!loaded) return@Scaffold
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).testTag("newMeetingPage").padding(16.dp), Arrangement.spacedBy(16.dp),
        ) {
            Group { Column(Modifier.padding(14.dp), Arrangement.spacedBy(10.dp)) {
                val words = KeyboardOptions(KeyboardCapitalization.Sentences)
                OutlinedTextField(
                    title, { title = it.replace('\n', ' ').take(MAX_MEETING_TITLE) }, Modifier.fillMaxWidth().testTag("what"), singleLine = true,
                    label = { Text(stringResource(R.string.meeting_what)) }, keyboardOptions = words,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ asking = "day" }, Modifier.testTag("day")) { Text(meetingWhen(at).substringBeforeLast(',')) }
                    OutlinedButton({ asking = "time" }, Modifier.testTag("time")) { Text(meetingClock(at)) }
                }
                if (over) Text(stringResource(R.string.meeting_over), color = MaterialTheme.colorScheme.error)
                OutlinedTextField(
                    place, { place = it.replace('\n', ' ').take(MAX_MEETING_PLACE) }, Modifier.fillMaxWidth().testTag("where"), singleLine = true,
                    label = { Text(stringResource(R.string.meeting_where)) }, keyboardOptions = words,
                )
                FlowRow(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                    for (one in MeetingSign.entries) {
                        val name = stringResource(signLook(one).second)
                        val frame = RoundedCornerShape(16.dp)
                        SignPicture(
                            one, 48.dp,
                            Modifier.border(3.dp, if (one == sign) MaterialTheme.colorScheme.primary else Color.Transparent, frame).clip(frame)
                                .selectable(one == sign, role = Role.RadioButton) { sign = one }.semantics { contentDescription = name }.testTag("sign/$one").padding(5.dp),
                        )
                    }
                }
            } }
            Group { Column(Modifier.padding(vertical = 14.dp), Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.meeting_with), Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.titleMedium)
                WithWhom(container, chat, target, groups, at, { groups = it; target = null }) { target = it }
            } }
            if (id != null) Text(stringResource(R.string.meeting_change_hint), style = MaterialTheme.typography.bodySmall)
            else Text(stringResource(R.string.meeting_versions), style = MaterialTheme.typography.bodySmall)
            state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            Button(
                {
                    val to = target!!
                    val meeting = Meeting(title.trim(), at, place.trim(), sign)
                    task.start {
                        if (id == null) container.client.proposeMeeting(to, meeting, meetingText(context, meeting))
                        else container.client.changeMeeting(to, id, meeting, meetingText(context, meeting.copy(revision = 2)))
                        "done"
                    }
                },
                Modifier.fillMaxWidth().testTag("propose"), enabled = !state.busy && title.isNotBlank() && !over && target != null,
            ) { Text(stringResource(if (id == null) R.string.meeting_propose else R.string.meeting_change_send)) }
        }
    }
    when (asking) {
        "day" -> {
            val today = remember { LocalDate.now().toEpochDay() * DAY_MILLIS }
            val picker = rememberDatePickerState(day, yearRange = LocalDate.now().year..LocalDate.now().year + 5, selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today
            })
            DatePickerDialog(
                { asking = null }, { TextButton({ picker.selectedDateMillis?.let { day = it }; asking = null }) { Text(stringResource(R.string.ok)) } },
                dismissButton = { TextButton({ asking = null }) { Text(stringResource(R.string.cancel)) } },
            ) { DatePicker(picker, Modifier.verticalScroll(rememberScrollState())) }
        }
        "time" -> {
            val picker = rememberTimePickerState(minutes / 60, minutes % 60, is24Hour = true)
            AlertDialog(
                { asking = null }, { TextButton({ minutes = picker.hour * 60 + picker.minute; asking = null }, Modifier.testTag("timeOk")) { Text(stringResource(R.string.ok)) } },
                dismissButton = { TextButton({ asking = null }) { Text(stringResource(R.string.cancel)) } },
                title = { Text(stringResource(R.string.meeting_time)) }, text = { TimeInput(picker) },
            )
        }
    }
}

private const val DAY_MILLIS = 86_400_000L

/** Ein Kontakt oder genau eine Gruppe. Darunter steht, wer das noch sieht und ob es sich vorher selbst löscht. */
@Composable
private fun WithWhom(
    container: AppContainer, fixed: String?, target: String?, groups: Boolean, at: Long, onArea: (Boolean) -> Unit, onTarget: (String) -> Unit,
) {
    val context = LocalContext.current
    val people by remember { container.store.observeContacts() }.collectAsStateWithLifecycle(emptyList())
    val all by remember { container.store.observeGroups() }.collectAsStateWithLifecycle(emptyList())
    val friends = people.filter { !it.blocked }
    val rounds = all.filter { it.status == GroupStatus.ACTIVE && !it.hidden }
    // Auch der offene versteckte Chat, von dem aus man hierher kam.
    val group = all.firstOrNull { it.chat == target }
    val contact by remember(target) { container.store.observeContact(target.orEmpty()) }.collectAsStateWithLifecycle(null)
    if (fixed != null) {
        if (group != null) GroupRow(group) else contact?.let { PersonRow(it, null, Modifier) }
    } else {
        Column(Modifier.padding(horizontal = 14.dp)) { AreaTabs(groups, onSelect = onArea) }
        Column(Modifier.selectableGroup()) {
            if (groups) for (one in rounds) GroupRow(one, Modifier.selectable(one.chat == target, role = Role.RadioButton) { onTarget(one.chat) }.testTag("with/${one.chat}")) {
                RadioButton(one.chat == target, null)
            } else for (one in friends) PersonRow(one, null, Modifier.selectable(one.username == target, role = Role.RadioButton) { onTarget(one.username) }.testTag("with/${one.username}")) {
                RadioButton(one.username == target, null)
            }
            if (if (groups) rounds.isEmpty() else friends.isEmpty()) Text(
                stringResource(if (groups) R.string.with_no_group else R.string.with_nobody), Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    StrangersWarning(container, group)
    val timer = if (group != null) group.timer else contact?.timer
    if (timer != null && System.currentTimeMillis() + timer * 1000L < at) Warning(stringResource(R.string.meeting_vanishes, timerLabel(context, timer)))
}

/** Wie viele in [group] das sehen, die man nicht kennt. */
@Composable
internal fun StrangersWarning(container: AppContainer, group: ChatGroup?) {
    val own = ownUsername(container)
    val members by remember(group?.id) { container.store.observeMembers(group?.id) }.collectAsStateWithLifecycle(null)
    val strangers = if (group == null || own.isEmpty()) 0 else members?.let { known ->
        // Versteckte zählen wie Fremde. Sonst verriete die Zahl, dass man sie kennt.
        val friendly = known.filter { it.listed && !it.request && !it.hidden }.map { it.username }
        group.members.count { it != own && it !in friendly }
    } ?: 0
    if (strangers > 0) Warning(pluralStringResource(R.plurals.meeting_strangers, strangers, strangers))
}

@Composable
private fun Warning(text: String) =
    Text(text, Modifier.padding(horizontal = 14.dp).testTag("warning"), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium)

@Composable
internal fun GroupRow(group: ChatGroup, modifier: Modifier = Modifier, end: @Composable () -> Unit = {}) = androidx.compose.foundation.layout.Row(
    modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), androidx.compose.ui.Alignment.CenterVertically,
) {
    Avatar(group.name, 40.dp, user = null)
    Column(Modifier.weight(1f)) {
        Text(group.name)
        Text(
            pluralStringResource(R.plurals.group_people, group.members.size, group.members.size), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    end()
}
