package de.kumpelfunk.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.store.GroupStatus

/** Wohin mit dem Text aus einer anderen App? Gesendet wird hier noch nichts. Verstecktes und Blockierte stehen nicht zur Wahl. */
@Composable
fun ShareScreen(container: AppContainer, text: String, onBack: () -> Unit, onPick: (String) -> Unit) {
    val people by remember { container.store.observeContacts() }.collectAsStateWithLifecycle(null)
    val all by remember { container.store.observeGroups() }.collectAsStateWithLifecycle(null)
    var groups by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = { PageBar(stringResource(R.string.share_title), onBack) },
        containerColor = if (LocalBackdrop.current) Color.Transparent else MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().testTag("share")) {
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                Group { Text(text, Modifier.padding(14.dp), maxLines = 3, overflow = TextOverflow.Ellipsis) }
                Text(stringResource(R.string.share_hint), style = MaterialTheme.typography.bodyMedium)
                AreaTabs(groups) { groups = it }
            }
            val friends = people?.filter { !it.blocked } ?: return@Column
            val rounds = all?.filter { it.status == GroupStatus.ACTIVE && !it.hidden } ?: return@Column
            if (if (groups) rounds.isEmpty() else friends.isEmpty()) Hint(stringResource(if (groups) R.string.with_no_group else R.string.with_nobody))
            LazyColumn {
                if (groups) items(rounds, key = { it.id }) { GroupRow(it, Modifier.clickable(role = Role.Button) { onPick(it.chat) }.testTag("shareTo/${it.chat}")) }
                else items(friends, key = { it.username }) {
                    PersonRow(it, null, Modifier.clickable(role = Role.Button) { onPick(it.username) }.testTag("shareTo/${it.username}"))
                }
            }
        }
    }
}
