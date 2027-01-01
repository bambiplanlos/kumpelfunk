package de.kumpelfunk.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.Plan
import de.kumpelfunk.core.content.MeetingSign
import de.kumpelfunk.core.meetings.MeetingView

/** Bild und Name der sechs Zeichen. */
fun signLook(sign: MeetingSign): Pair<Int, Int> = when (sign) {
    MeetingSign.GRILL -> R.drawable.ic_meet_grill to R.string.sign_grill
    MeetingSign.CINEMA -> R.drawable.ic_meet_cinema to R.string.sign_cinema
    MeetingSign.FOOD -> R.drawable.ic_meet_food to R.string.sign_food
    MeetingSign.SPORT -> R.drawable.ic_meet_sport to R.string.sign_sport
    MeetingSign.PARTY -> R.drawable.ic_meet_party to R.string.sign_party
    MeetingSign.OTHER -> R.drawable.ic_meet_other to R.string.sign_other
}

@Composable
fun SignPicture(sign: MeetingSign, size: Dp = 44.dp, modifier: Modifier = Modifier) =
    Image(painterResource(signLook(sign).first), null, modifier.size(size).clip(RoundedCornerShape(12.dp)))

/** Die ersten Gesichter und wie viele es noch sind. */
@Composable
fun Faces(people: List<String>, size: Dp = 26.dp) {
    if (people.isEmpty()) return
    val names = people.map { displayName(it) }.joinToString()
    Row(Modifier.semantics { contentDescription = names }, Arrangement.spacedBy((-7).dp), Alignment.CenterVertically) {
        for (name in people.take(4)) Avatar(name, size, ring = MaterialTheme.colorScheme.onSurface)
        if (people.size > 4) Text(stringResource(R.string.home_more, people.size - 4), Modifier.padding(start = 12.dp), fontWeight = FontWeight.Bold)
    }
}

/**
 * „Dabei“ und „Kann nicht“. Noch einmal Antippen nimmt die Antwort zurück. [ground] ist die Farbe dahinter, damit alles lesbar bleibt,
 * auch wenn die Sprechblase durchsichtig ist.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnswerButtons(id: String, own: Boolean?, enabled: Boolean, ink: Color, ground: Color, onAnswer: (Boolean?) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in listOf(true to R.string.meeting_going, false to R.string.meeting_not)) {
            val on = own == value
            Pick(
                (if (on) "✓ " else "") + stringResource(label), on, if (on) ink else ground, if (on) ground else ink,
                // Keine Optionsfelder: Ein gewähltes ließe sich mit TalkBack nicht mehr antippen, also auch nicht zurücknehmen.
                Modifier.clickable(enabled, role = Role.Button) { onAnswer(if (on) null else value) }.semantics { selected = on }.testTag("answer/$id/$value"), enabled,
            )
        }
    }

/** Ein runder Knopf, mindestens 48 dp hoch zum Treffen. */
@Composable
private fun Pick(text: String, on: Boolean, area: Color, ink: Color, modifier: Modifier, enabled: Boolean = true) =
    Box(Modifier.clip(CircleShape).then(modifier).heightIn(min = 48.dp), Alignment.Center) {
        Text(
            text, Modifier.background(area, CircleShape).border(1.dp, if (on) area else ink.copy(alpha = .6f), CircleShape).padding(horizontal = 14.dp, vertical = 7.dp),
            color = if (enabled) ink else ink.copy(alpha = .6f), style = MaterialTheme.typography.labelLarge,
        )
    }

/** Der Ort. Geöffnet wird die Karten-App erst nach der Nachfrage, denn ihr Anbieter erfährt ihn dann. */
@Composable
fun Place(place: String, ink: Color, ground: Color) {
    var asking by rememberSaveable { mutableStateOf(false) }
    var missing by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ground).border(1.dp, ink.copy(alpha = .5f), RoundedCornerShape(12.dp))
            .clickable(role = Role.Button) { asking = true }.testTag("place").padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(place, color = ink)
        Text(stringResource(if (missing) R.string.place_no_app else R.string.place_open), color = ink, style = MaterialTheme.typography.bodySmall)
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, title = { Text(stringResource(R.string.place_question)) },
        text = { Text(stringResource(R.string.place_explain, place)) },
        confirmButton = {
            TextButton({
                asking = false
                missing = try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place))))
                    false
                } catch (_: ActivityNotFoundException) {
                    true
                }
            }, Modifier.testTag("placeOpen")) { Text(stringResource(R.string.place_confirm)) }
        },
        dismissButton = { TextButton({ asking = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Das Treffen in der Sprechblase. [active] ist falsch, wenn man hier gerade nichts senden kann. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MeetingCard(container: AppContainer, view: MeetingView, active: Boolean, ground: Color, onChange: () -> Unit) {
    val ink = LocalContentColor.current
    val meeting = view.meeting
    val message = view.message
    val context = LocalContext.current
    val me = ownUsername(container)
    val task = viewModel<TaskViewModel>(key = "meeting/${message.chat}/${message.id}")
    val state by task.state.collectAsStateWithLifecycle()
    var cancelling by rememberSaveable { mutableStateOf(false) }
    val open = active && !meeting.cancelled && meeting.at > System.currentTimeMillis()
    Column(Modifier.fillMaxWidth().testTag("meeting/${message.id}"), Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SignPicture(meeting.sign)
            Column(Modifier.weight(1f).halo()) {
                Text(meeting.title, fontWeight = FontWeight.Bold, textDecoration = if (meeting.cancelled) TextDecoration.LineThrough else null)
                Text(meetingWhen(meeting.at), style = MaterialTheme.typography.bodyMedium)
                if (meeting.cancelled) Text(stringResource(R.string.meeting_cancelled), fontWeight = FontWeight.Bold)
            }
        }
        if (meeting.place.isNotEmpty() && !meeting.cancelled) Place(meeting.place, ink, ground)
        if (!meeting.cancelled) {
            val going = view.going.toList() + listOfNotNull(me.takeIf { view.own == true && it.isNotEmpty() })
            Faces(going)
            if (view.by != null) AnswerButtons(message.id, view.own, open && !state.busy, ink, ground) {
                task.start { container.answerMeeting(message.chat, message.id, it); "" }
            }
        }
        state.error?.let { Text(stringResource(it), Modifier.halo(), style = MaterialTheme.typography.bodySmall) }
        val names = nameLookup()
        Column(Modifier.halo()) {
            val small = MaterialTheme.typography.bodySmall
            Text(if (view.by == null) stringResource(R.string.meeting_by_me) else stringResource(R.string.meeting_by, names(view.by!!)), style = small)
            if (!meeting.cancelled) {
                val you = stringResource(R.string.you)
                fun list(people: Set<String>, own: Boolean) = (listOfNotNull(you.takeIf { own }) + people.map(names)).joinToString()
                Text(stringResource(R.string.meeting_who_going, list(view.going, view.own == true)), style = small)
                if (view.not.isNotEmpty() || view.own == false) Text(stringResource(R.string.meeting_who_not, list(view.not, view.own == false)), style = small)
            }
        }
        if (view.by == null && open) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pick(stringResource(R.string.meeting_change), false, ground, ink, Modifier.clickable(!state.busy, role = Role.Button, onClick = onChange).testTag("change/${message.id}"))
            Pick(stringResource(R.string.meeting_cancel), false, ground, ink, Modifier.clickable(!state.busy, role = Role.Button) { cancelling = true }.testTag("cancel/${message.id}"))
        }
    }
    if (cancelling) ConfirmDialog(
        stringResource(R.string.meeting_cancel_question), stringResource(R.string.meeting_cancel_explain), R.string.meeting_cancel, { cancelling = false },
    ) { task.start { container.client.cancelMeeting(message.chat, message.id, meetingText(context, meeting.copy(cancelled = true))); "" } }
}

/** Ein Treffen außerhalb des Chats. Bei Gruppen steht immer dabei, welche es ist. */
@Composable
fun PlanCard(container: AppContainer, plan: Plan, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val task = viewModel<TaskViewModel>(key = "meeting/${plan.chat}/${plan.id}")
    val state by task.state.collectAsStateWithLifecycle()
    val me = ownUsername(container)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHighest).clickable(role = Role.Button, onClick = onOpen)
            .testTag("plan/${plan.id}").padding(12.dp),
        Arrangement.spacedBy(6.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SignPicture(plan.meeting.sign)
                Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                    Text(plan.meeting.title, fontWeight = FontWeight.Bold)
                    Text(meetingWhen(plan.meeting.at, near = true), style = MaterialTheme.typography.bodyMedium)
                    if (plan.meeting.place.isNotEmpty()) Text(plan.meeting.place, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(if (plan.isGroup) R.string.plan_group else R.string.plan_with, plan.title), style = MaterialTheme.typography.bodyMedium,
                        color = if (plan.isGroup) colors.primary else colors.onSurface,
                    )
                    Faces(plan.going.toList() + listOfNotNull(me.takeIf { plan.own == true && it.isNotEmpty() }))
                    if (!plan.open) plan.own?.let {
                        Text(stringResource(if (it) R.string.plan_going else R.string.plan_not), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
            if (plan.open) AnswerButtons(plan.id, plan.own, !state.busy, colors.primary, colors.surfaceContainerHighest) {
                task.start { container.answerMeeting(plan.chat, plan.id, it); "" }
            }
            state.error?.let { Text(stringResource(it), color = colors.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** Die beiden Bereiche. Gruppen und Kumpels stehen nie in einer Liste. */
@Composable
fun AreaTabs(groups: Boolean, openFriends: Int = 0, openGroups: Int = 0, onSelect: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(8.dp),
) {
    val colors = MaterialTheme.colorScheme
    for ((value, label, count) in listOf(Triple(false, R.string.area_friends, openFriends), Triple(true, R.string.area_groups, openGroups))) {
        val on = value == groups
        Row(
            Modifier.weight(1f).clip(CircleShape).background(if (on) colors.primary else colors.surfaceContainerHigh)
                .border(1.dp, colors.primary, CircleShape).selectable(on, role = Role.Tab) { onSelect(value) }.testTag("area/$value")
                .heightIn(min = 48.dp).padding(horizontal = 12.dp),
            Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
        ) {
            Text(stringResource(label), color = if (on) colors.onPrimary else colors.onSurface, style = MaterialTheme.typography.labelLarge)
            if (count > 0) {
                val spoken = stringResource(R.string.area_open, count)
                Text(
                    "$count", Modifier.semantics { contentDescription = spoken }.background(colors.error, CircleShape).padding(horizontal = 7.dp, vertical = 1.dp),
                    color = colors.onError, style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}
