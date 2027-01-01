package de.kumpelfunk.app.ui

import de.kumpelfunk.app.data.Hit
import de.kumpelfunk.app.data.AppStyle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.clip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.ChatPreview
import de.kumpelfunk.app.data.glows
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.status.SeenStatus
import de.kumpelfunk.core.store.Contact
import androidx.compose.foundation.lazy.LazyListScope
import de.kumpelfunk.core.store.StoredMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

enum class ChatFilter { ALL, UNREAD, GROUPS, VERIFIED }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatListScreen(
    container: AppContainer, bottomBar: @Composable () -> Unit, onAdd: () -> Unit, onBackup: () -> Unit, onHidden: () -> Unit,
    onShowCode: () -> Unit, onScan: () -> Unit, onInvite: () -> Unit, onShareMoment: () -> Unit,
    onOpen: (String) -> Unit, onPage: (String) -> Unit,
) {
    val chats by remember { container.store.observeChats() }.collectWhileVisible()
    val statuses by container.client.statuses.collectAsStateWithLifecycle()
    val waiting by remember { container.store.observeRequests() }.collectWhileVisible()
    // Außerhalb der Liste, denn die verschwindet, solange die App nicht zu sehen ist. Stelle und Offenes bleiben so.
    val scroll = rememberLazyListState()
    val rows = rememberSaveableStateHolder()
    var filter by rememberSaveable { mutableStateOf(ChatFilter.ALL) }
    // Bewusst nicht gesichert: Der Suchtext kann vertraulich sein.
    var search by remember { mutableStateOf<String?>(null) }
    // Ebenso für die Treffer, jede neue Suche fängt oben an.
    val hitScroll = remember(search != null) { LazyListState() }
    BackHandler(search != null) { search = null }
    MainScaffold(
        topBar = {
            val text = search
            val style = LocalStyle.current
            if (text != null) SearchBar(text, { search = it }) { search = null }
            else Column {
                GrowingTopBar(
                    {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (style == AppStyle.SEAM || style.glows) Icon(
                                painterResource(R.drawable.ic_hammers), null,
                                tint = if (LocalBackdrop.current) MaterialTheme.colorScheme.primary else styleColors().vein,
                            )
                            Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    actions = {
                        if (style != AppStyle.TIDY) IconButton({ search = "" }) { Icon(Icons.Default.Search, stringResource(R.string.search)) }
                        if (style.glows) GlowActions(container, onPage)
                        else IconButton({ onPage(CALENDAR) }, Modifier.testTag("openCalendar")) { Icon(Icons.Default.DateRange, stringResource(R.string.calendar_title)) }
                    },
                    colors = mainTopBarColors(),
                )
                if (style == AppStyle.TIDY) SearchField { search = "" }
            }
        },
        bottomBar = bottomBar,
        floatingActionButton = {
            // Auf dem Startbild stehen die beiden Wege schon als Knöpfe.
            if (search == null && !(chats.isNullOrEmpty() && waiting.isNullOrEmpty())) ExtendedFloatingActionButton(
                onAdd, containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Default.Add, null)
                Text(stringResource(R.string.chats_new), Modifier.padding(start = 8.dp))
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()) {
            ConnectionBanner(container)
            val list = chats ?: return@Column
            // Erst wenn beides geladen ist, sonst blitzte bei einer Anfrage kurz das Startbild auf.
            val requests = waiting ?: return@Column
            val text = search
            if (text != null) {
                LaunchedEffect(text) {
                    // Erst nach einer Tipp-Pause, das Prüfen dauert mit Absicht.
                    delay(400)
                    if (withContext(Dispatchers.IO) { container.store.isHiddenCode(text) }) onHidden()
                }
                SearchResults(container, list, text, hitScroll, onOpen)
                return@Column
            }
            val groups = list.any { it.isGroup }
            if (!groups && filter == ChatFilter.GROUPS) filter = ChatFilter.ALL
            val visible = list.filter {
                when (filter) {
                    ChatFilter.ALL -> true
                    ChatFilter.UNREAD -> it.unread > 0
                    ChatFilter.GROUPS -> it.isGroup
                    ChatFilter.VERIFIED -> it.verified
                }
            }
            // Unten Platz, damit „Neuer Chat“ den letzten Eintrag nicht verdeckt.
            rows.SaveableStateProvider("chats") {
                LazyColumn(
                    Modifier.testTag("chatList"), state = scroll, contentPadding = PaddingValues(bottom = 88.dp),
                ) {
                    // Rollt mit, sonst bleibt bei großer Schrift unter den Hinweisen kein Platz für die Chats.
                    item("top") {
                        // Nie ganz leer: Sonst merkt sich die Liste den Eintrag darunter, und neue Hinweise landen über dem Bildrand.
                        Column(Modifier.heightIn(min = 1.dp)) {
                            QuietCard(container)
                            PushBlockedCard(container)
                            BackupReminderCard(container, onBackup)
                            // Im selben Eintrag wie die Hinweise. Als eigener bliebe er stehen und schöbe neue Hinweise oben aus dem Bild.
                            if (list.isEmpty() && requests.isEmpty()) StartPicture(onShowCode, onScan, onInvite)
                            MomentsRow(container, contacts = list.isNotEmpty(), onShareMoment)
                            if (!LocalStyle.current.glows) ClipsLine(container, contacts = list.isNotEmpty(), onPage)
                            if (list.isNotEmpty()) FilterRow(filter, list.count { it.unread > 0 }, groups) { filter = it }
                            if (list.isNotEmpty() && visible.isEmpty()) {
                                Hint(stringResource(if (filter == ChatFilter.UNREAD) R.string.filter_unread_empty else R.string.filter_verified_empty))
                            }
                        }
                    }
                    requestCards(container, requests)
                    items(visible, key = { it.username }) { ChatRow(it, statusFor(it, statuses)) { onOpen(it.username) } }
                }
            }
        }
    }
}

private fun LazyListScope.requestCards(container: AppContainer, requests: List<Contact>) =
    items(requests, key = { "request/${it.username}" }) { RequestCard(container, it) }

@Composable
private fun FilterRow(selected: ChatFilter, unread: Int, groups: Boolean, onSelect: (ChatFilter) -> Unit) = Row(
    Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp),
) {
    for ((filter, label) in listOfNotNull(
        ChatFilter.ALL to stringResource(R.string.filter_all),
        ChatFilter.UNREAD to
            if (unread > 0) stringResource(R.string.filter_unread_count, unread) else stringResource(R.string.filter_unread),
        if (groups) ChatFilter.GROUPS to stringResource(R.string.filter_groups) else null,
        ChatFilter.VERIFIED to stringResource(R.string.filter_verified),
    )) {
        FilterChip(
            filter == selected, { onSelect(filter) }, { Text(label) }, Modifier.testTag("filter/$filter"),
            shape = RoundedCornerShape(16.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(text: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val ink = mainTopBarColors().titleContentColor
    GrowingTopBar(
        {
            TextField(
                text, onChange, Modifier.fillMaxWidth().focusRequester(focus).testTag("search"), singleLine = true,
                placeholder = { Text(stringResource(R.string.search_hint)) },
                // Die Tastatur soll sich nicht merken, wonach gesucht wurde.
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedTextColor = ink, unfocusedTextColor = ink, cursorColor = ink,
                    focusedPlaceholderColor = ink, unfocusedPlaceholderColor = ink,
                ),
            )
        },
        navigationIcon = {
            IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.search_close)) }
        },
        colors = mainTopBarColors(),
    )
}

@Composable
private fun SearchResults(
    container: AppContainer, chats: List<ChatPreview>, text: String, scroll: LazyListState, onOpen: (String) -> Unit,
) {
    val wanted = text.trim()
    if (wanted.isEmpty()) return
    val names = chats.filter { it.title.contains(wanted, ignoreCase = true) || !it.isGroup && it.username.contains(wanted, ignoreCase = true) }
    // Ohne Schlüssel, damit beim Weitertippen die Treffer stehen bleiben.
    val found = remember { mutableStateOf<List<Hit>?>(null) }
    // Kein „by“: Sonst läse die Liste den Stand erst beim Messen. Beim Verlassen ist er leer, sie mäße nur die Namen und spränge nach oben.
    val hits = remember(wanted) {
        flow {
            delay(200)
            emitAll(container.store.observeHits(wanted))
        }
    }.collectWhileVisible(found).value
    // Nach der Rückkehr zur App: Die Namen sind vor den Nachrichten da, und auf der kürzeren Liste ginge die Stelle verloren.
    // Beim Verlassen gemerkt, denn die Seite wird danach nicht immer neu aufgebaut.
    fun scrolled() = scroll.firstVisibleItemIndex > 0 || scroll.firstVisibleItemScrollOffset > 0
    var returning by remember { mutableStateOf(scrolled()) }
    LifecycleStartEffect(scroll) { onStopOrDispose { returning = scrolled() } }
    if (returning && hits == null) return
    if (names.isEmpty() && hits?.isEmpty() == true) Hint(stringResource(R.string.search_empty))
    LazyColumn(Modifier.testTag("hits"), state = scroll) {
        items(names, key = { "chat/${it.username}" }) { ChatRow(it) { onOpen(it.username) } }
        if (!hits.isNullOrEmpty()) item {
            Text(
                stringResource(R.string.search_messages), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
            )
        }
        items(hits.orEmpty(), key = { "message/${it.message.chat}/${it.message.outgoing}/${it.message.id}" }) { (hit, concealed) ->
            val chat = chats.firstOrNull { it.username == hit.chat } ?: ChatPreview(hit.chat, false, hit, 0)
            ChatRow(chat.copy(last = hit, unread = 0, concealed = concealed), concealedText = R.string.search_concealed) { onOpen(hit.chat) }
        }
    }
}

/** Zeigt, dass „Nicht stören“ an ist, und verschwindet zur gewählten Zeit von selbst. */
@Composable
internal fun QuietCard(container: AppContainer) {
    val until by container.settings.quietUntil.collectAsStateWithLifecycle()
    if (!quietNow(container)) return
    Card(Modifier.fillMaxWidth().padding(12.dp)) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.quiet_title), style = MaterialTheme.typography.titleMedium)
            Text(
                if (until == Long.MAX_VALUE) stringResource(R.string.quiet_forever)
                else stringResource(R.string.quiet_until, clockText(LocalContext.current, until)),
            )
            TextButton({ container.settings.setQuietUntil(0) }, Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.quiet_off))
            }
        }
    }
}

@Composable
internal fun PushBlockedCard(container: AppContainer) {
    val blocked by container.pushBlocked.collectAsStateWithLifecycle()
    if (!blocked) return
    Card(Modifier.fillMaxWidth().padding(12.dp)) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.push_blocked_title), style = MaterialTheme.typography.titleMedium)
            SelectionContainer { Text(stringResource(R.string.push_blocked_text)) }
            TextButton({ container.startPush() }, Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.push_blocked_retry))
            }
        }
    }
}

/** Sieht aus wie ein Eingabefeld, öffnet aber dieselbe Suche wie die Lupe. */
@Composable
private fun SearchField(onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp).clip(RoundedCornerShape(24.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 16.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.search), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Eine Zeile mit Bild in Chatliste und Kontakten. [color] ist die Farbe von Kontakt oder Gruppe. */
@Composable
fun ListRow(color: Color, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) = Column {
    val colors = MaterialTheme.colorScheme
    val style = LocalStyle.current
    val tile = RoundedCornerShape(22.dp)
    Row(
        if (style == AppStyle.COLORFUL) Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().clip(tile)
            .background(contactTint(color, !colors.isLight())).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp)
        else if (style.glows) Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().glowCard(style).clip(tile)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp)
        else Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically, content,
    )
    if (style == AppStyle.SEAM) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
}

/** [status] nur in der Chatliste, nie bei Gruppen und Verstecktem. [concealed]: ohne Name und Text, siehe [de.kumpelfunk.app.data.RecentChat]. */
@Composable
fun ChatRow(chat: ChatPreview, status: SeenStatus? = null, concealed: Boolean = chat.concealed, concealedText: Int = R.string.home_new_message, onClick: () -> Unit) = ListRow(chatColor(chat.username, chat.title), onClick) {
    Box {
        if (chat.isGroup) Avatar(chat.title, user = null, verified = chat.verified) else Avatar(chat.username, verified = chat.verified)
        // Oben, denn unten sitzt der Haken für „geprüft“.
        if (status != null) StatusDot(status, Modifier.align(Alignment.TopEnd).offset(3.dp, (-3).dp))
    }
    Column(Modifier.weight(1f)) {
        Text(chat.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            if (concealed) stringResource(concealedText) else previewText(chat.last),
            color = if (chat.unread > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (chat.unread > 0) FontWeight.SemiBold else null,
            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    Column(horizontalAlignment = Alignment.End) {
        chat.last?.let {
            Text(
                listTimeText(LocalContext.current, it.timestamp, System.currentTimeMillis()),
                style = MaterialTheme.typography.labelSmall,
                color = if (chat.unread > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (chat.unread > 0) {
            Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
                Text("${chat.unread}")
            }
        }
    }
}

@Composable
fun VerifiedIcon() {
    Spacer(Modifier.width(4.dp))
    Icon(
        Icons.Default.CheckCircle, stringResource(R.string.verified), Modifier.size(16.dp),
        tint = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun previewText(message: StoredMessage?): String = when (val content = message?.content) {
    is Content.Text -> own(message, shortText(LocalContext.current, content))
    is Content.Once -> own(message, onceText(LocalContext.current, content))
    is Content.Image -> own(message, stringResource(R.string.chats_photo))
    is Content.Video -> own(message, stringResource(R.string.chats_video))
    is Content.Voice -> own(message, stringResource(R.string.chats_voice))
    is Content.Timer -> timerNotice(LocalContext.current, displayName(message.chat), message.outgoing, content.seconds)
    // Reaktionen stehen nie als eigene Nachricht im Verlauf.
    is Content.GroupNotice -> groupNotice(LocalContext.current, message, content, nameLookup())
    is Content.CallNotice -> callNotice(LocalContext.current, message.outgoing, content)
    Content.Unknown, is Content.Reaction, is Content.InGroup, is Content.GroupState, Content.GroupLeave -> stringResource(R.string.message_unknown)
    Content.Deleted -> own(message, stringResource(R.string.message_deleted))
    null -> stringResource(if (message == null) R.string.chats_no_messages else R.string.message_undecryptable)
}

@Composable
private fun own(message: StoredMessage, text: String) = when {
    message.outgoing -> stringResource(R.string.chats_own, text)
    message.sender != null -> stringResource(R.string.chats_from, displayName(message.sender!!), text)
    else -> text
}
