package de.kumpelfunk.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.store.ownTitle
import de.kumpelfunk.core.store.title

/** Die Leiste unten auf den drei Hauptseiten. */
@Composable
fun BottomBar(selected: String, onSelect: (String) -> Unit) = NavigationBar {
    val tabs = listOf(
        Triple(CHATS, R.string.tab_chats, painterResource(R.drawable.ic_chat)),
        Triple(CONTACTS, R.string.tab_contacts, rememberVectorPainter(Icons.Default.Person)),
        Triple(SETTINGS, R.string.settings_title, rememberVectorPainter(Icons.Default.Settings)),
    )
    for ((route, label, icon) in tabs) {
        NavigationBarItem(
            selected == route, { onSelect(route) }, { Icon(icon, null) }, Modifier.testTag("tab/$route"),
            label = { Text(stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(container: AppContainer, bottomBar: @Composable () -> Unit, onAdd: () -> Unit, onOpen: (String) -> Unit) {
    val contacts by remember { container.store.observeContacts() }.collectAsStateWithLifecycle(null)
    MainScaffold(
        topBar = {
            TopAppBar(
                { Text(stringResource(R.string.tab_contacts), fontWeight = FontWeight.Bold) },
                actions = { IconButton(onAdd) { Icon(Icons.Default.Add, stringResource(R.string.add_title)) } },
                colors = mainTopBarColors(),
            )
        },
        bottomBar = bottomBar,
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ConnectionBanner(container)
            val list = contacts ?: return@Column
            if (list.isEmpty()) Hint(stringResource(R.string.contacts_empty_title), stringResource(R.string.contacts_empty_text))
            LazyColumn {
                items(list, key = { it.username }) { contact ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(contact.username) }.padding(horizontal = 16.dp, vertical = 10.dp),
                        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                    ) {
                        Avatar(contact.username)
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(contact.title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (contact.verified) VerifiedIcon()
                            }
                            if (contact.nickname != null) {
                                Text(contact.ownTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (contact.blocked) {
                                Text(stringResource(R.string.contact_blocked), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
