package de.kumpelfunk.app.ui

import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.polls.PollView

/** Die Umfrage in der Sprechblase. [active] ist falsch, wenn man hier gerade nichts senden kann. [ground] ist die Farbe dahinter. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun PollCard(container: AppContainer, view: PollView, active: Boolean, ground: Color, onLongPress: () -> Unit) {
    val message = view.message
    val poll = view.poll
    val ink = LocalContentColor.current
    val accent = bubbleAccent()
    val me = ownUsername(container)
    val names = nameLookup()
    val you = stringResource(R.string.you)
    val task = viewModel<TaskViewModel>(key = "poll/${message.chat}/${message.id}")
    val state by task.state.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf(false) }
    var closing by rememberSaveable { mutableStateOf(false) }
    val open = active && !poll.closed
    val small = MaterialTheme.typography.bodySmall
    Column(Modifier.fillMaxWidth().testTag("poll/${message.id}"), Arrangement.spacedBy(4.dp)) {
        Column(Modifier.halo()) {
            Text(poll.question, fontWeight = FontWeight.Bold)
            if (poll.many) Text(stringResource(R.string.poll_many), style = small)
        }
        poll.options.forEachIndexed { index, option ->
            val on = index in view.own
            Column(
                // Keine Optionsfelder: Ein gewähltes ließe sich mit TalkBack nicht mehr antippen, also auch nicht zurücknehmen.
                Modifier.fillMaxWidth().combinedClickable(
                    open && !state.busy, role = Role.Button, onLongClickLabel = stringResource(R.string.message_actions), onLongClick = onLongPress,
                ) { task.start { container.client.toggleVote(message.chat, message.id, index); "" } }.semantics { selected = on }.testTag("vote/${message.id}/$index").heightIn(min = 48.dp).padding(vertical = 5.dp),
                Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.haloBacking(0.dp).size(22.dp).clip(CircleShape).then(if (on) Modifier.background(accent) else Modifier.border(2.dp, accent, CircleShape)),
                        Alignment.Center,
                    ) { if (on) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = ground) }
                    Text(option, Modifier.weight(1f).halo())
                    val people = view.votes[index] + listOfNotNull(me.takeIf { on && it.isNotEmpty() })
                    // Vorgelesen heißt man selbst „Du“, das Gesicht bleibt das eigene.
                    if (people.isNotEmpty()) Box(Modifier.clearAndSetSemantics { contentDescription = people.joinToString { if (it == me) you else names(it) } }) { Faces(people, 22.dp) }
                    Text("${view.count(index)}", Modifier.halo(), fontWeight = FontWeight.Bold)
                }
                Box(Modifier.padding(start = 31.dp).fillMaxWidth().haloBacking(0.dp).height(6.dp).clip(CircleShape).background(ink.copy(alpha = .25f))) {
                    val share = if (view.voters == 0) 0f else view.count(index).toFloat() / view.voters
                    if (share > 0) Box(Modifier.fillMaxWidth(share).height(6.dp).clip(CircleShape).background(accent))
                }
            }
        }
        state.error?.let { Text(stringResource(it), Modifier.halo(), style = small) }
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Column(Modifier.align(Alignment.CenterVertically).halo()) {
                if (poll.closed) Text(stringResource(R.string.poll_closed), fontWeight = FontWeight.Bold, style = small)
                Text(if (view.voters == 0) stringResource(R.string.poll_no_votes) else pluralStringResource(R.plurals.poll_voters, view.voters, view.voters), style = small)
            }
            Row {
                if (view.by == null && open) Link(R.string.poll_end, "pollEnd/${message.id}", accent, !state.busy) { closing = true }
                if (view.voters > 0) Link(R.string.poll_who, "pollWho/${message.id}", accent) { asking = true }
            }
        }
    }
    if (closing) ConfirmDialog(stringResource(R.string.poll_end_question), stringResource(R.string.poll_end_explain), R.string.poll_end, { closing = false }) {
        task.start { container.client.closePoll(message.chat, message.id); "" }
    }
    if (asking) {
        AlertDialog(
            { asking = false }, { TextButton({ asking = false }) { Text(stringResource(R.string.ok)) } }, title = { Text(stringResource(R.string.poll_who)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).testTag("pollVoters"), Arrangement.spacedBy(10.dp)) {
                    Text(poll.question)
                    poll.options.forEachIndexed { index, option ->
                        Column {
                            Text("$option (${view.count(index)})", fontWeight = FontWeight.Bold)
                            val people = listOfNotNull(you.takeIf { index in view.own }) + view.votes[index].map(names)
                            Text(people.joinToString().ifEmpty { stringResource(R.string.poll_nobody) })
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun Link(text: Int, tag: String, color: Color, enabled: Boolean = true, onClick: () -> Unit) = Box(
    Modifier.clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick).testTag(tag).heightIn(min = 48.dp).padding(horizontal = 8.dp), Alignment.Center,
) { Text(stringResource(text), Modifier.halo(), color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall) }
