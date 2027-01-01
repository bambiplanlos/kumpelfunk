package de.kumpelfunk.app.data

import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import androidx.core.content.ContextCompat
import de.kumpelfunk.app.call.CallAudio
import de.kumpelfunk.app.call.CallNetwork
import de.kumpelfunk.app.call.CallPictures
import de.kumpelfunk.app.call.CallNotifications
import de.kumpelfunk.app.call.CallRoute
import de.kumpelfunk.app.service.ExpiryWorker
import de.kumpelfunk.app.service.FetchWorker
import de.kumpelfunk.app.service.NotificationDetail
import de.kumpelfunk.app.service.Notifier
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.call.CallState
import de.kumpelfunk.core.call.Calls
import de.kumpelfunk.core.client.AttachmentLoads
import de.kumpelfunk.core.client.ConnectionState
import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.client.LoadReason
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.net.HttpServerApi
import de.kumpelfunk.core.net.ServerApi
import de.kumpelfunk.core.crypto.ScannedCode
import de.kumpelfunk.core.status.OwnStatus
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.StoredMessage
import java.io.File
import java.io.IOException
import java.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import de.kumpelfunk.core.backup.BackupUnreadableException
import de.kumpelfunk.core.backup.Backups
import de.kumpelfunk.core.store.title
import java.io.InputStream
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.OutputStream
import android.os.SystemClock
import de.kumpelfunk.app.security.AppLock
import de.kumpelfunk.app.security.HiddenDoor
import de.kumpelfunk.app.security.isShut
import de.kumpelfunk.app.ui.clearSharedCodes
import de.kumpelfunk.app.video.VideoPreparer

/** Die Datei mit der Sicherung ließ sich nicht schreiben oder lesen. */
class BackupFileException(cause: Throwable) : Exception("backup file", cause)

/** Baut alle Teile der App einmal zusammen. Öffnet die Datenbank, also nicht im UI-Thread erzeugen. */
class AppContainer(
    context: Context, api: ServerApi? = null, name: String = "main",
    val door: HiddenDoor = HiddenDoor(SystemClock::elapsedRealtime),
    private val lock: AppLock = AppLock(SystemClock::elapsedRealtime),
    private val deviceSecure: () -> Boolean = { context.getSystemService(KeyguardManager::class.java).isDeviceSecure },
    /** Ob der Sperrbildschirm von Android zu sehen ist. Auf einem Handy ohne einen solchen immer false. */
    private val phoneLocked: () -> Boolean = { context.getSystemService(KeyguardManager::class.java).isKeyguardLocked },
) {
    private val appContext = context.applicationContext
    private val dir = File(context.noBackupFilesDir, name).apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connection: Job? = null
    private val vault = KeyVault(File(dir, "keys"))

    val settings = Settings(context, name)
    val wallpapers = Wallpapers(EncryptedImageFiles(File(dir, "wallpapers"), vault.key("images"))) { settings.chatBackground.value }
    val store = SqlKumpelfunkStore(File(dir, "kumpelfunk.db"), vault.key("database"))
    private val crypto = SignalCryptoEngine(store)
    private val images = EncryptedImageFiles(File(dir, "images"), vault.key("images"))
    private val backups = Backups(store, crypto, images, Clock.systemUTC())
    val client = KumpelfunkClient(
        store, crypto, api ?: HttpServerApi.create { settings.serverUrl }, images, Clock.systemUTC(),
        elapsedMillis = SystemClock::elapsedRealtime,
    )

    private val loads = AttachmentLoads(
        scope, store::observePresent, { FreeNetwork.isFree(appContext) },
        // Einmal für alle, denn Android erlaubt nur eine begrenzte Zahl. Ein alter Stand darf später nichts anhalten.
        FreeNetwork.watch(appContext).shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1),
    ) { message, beforeStart ->
        // Bleibt verschlossen auf dem Handy liegen, hier gibt es also nichts zu zeigen.
        if (message.content is Content.Once) ByteArray(0).also { client.fetchOnce(message, beforeStart) } else client.loadAttachment(message, beforeStart)
    }

    /**
     * Lädt auch weiter, wenn der Chat nicht mehr zu sehen ist. Nur was dann noch wartet und nicht angetippt wurde,
     * fällt weg.
     */
    suspend fun loadAttachment(message: StoredMessage, reason: LoadReason = LoadReason.TAPPED): ByteArray =
        if (client.hasAttachment(message)) client.loadAttachment(message) else loads.load(message, reason)

    /** Wie [loadAttachment], öffnet aber nichts. */
    suspend fun fetchOnce(message: StoredMessage, reason: LoadReason) { if (!client.hasAttachment(message)) loads.load(message, reason) }

    val application get() = appContext as Application

    /** Beim letzten Wählen kam schon der Hinweis auf das Datenvolumen. */
    @Volatile var mobileVideoAsked = false
    val callPictures = CallPictures()
    val calls = Calls(
        client, scope, { relay, events -> CallAudio(context, relay, callPictures, events) },
        SystemClock::elapsedRealtime, ::phoneBusy, { settings.isQuiet() },
    )
    val callRoute = CallRoute(context.applicationContext, calls)

    /** Zeigt einen Anruf an und hält die App dafür am Leben. Nur die echte App setzt das, Tests nicht. */
    var showCall: (CallState.Call) -> Unit = {}

    @Volatile private var callEnded = 0L

    /** Wer anruft, oder null, wenn es an dieser Stelle niemand sehen soll. */
    fun callName(
        call: CallState.Call, forNotification: Boolean = false,
        deviceLocked: Boolean = appContext.getSystemService(KeyguardManager::class.java).isDeviceLocked,
    ): String? {
        val contact = store.contact(call.peer)
        val secret = store.isHidden(call.peer) && (forNotification || deviceLocked || call is CallState.Incoming)
        // Die Mitteilung zum laufenden Gespräch bleibt stehen, auch wenn das Handy erst später gesperrt wird.
        val later = forNotification && call !is CallState.Incoming && !settings.callNameLocked.value
        val quiet = later || forNotification && settings.notificationDetail.value == NotificationDetail.NONE
        if (contact == null || secret || quiet || deviceLocked && !settings.callNameLocked.value) return null
        return contact.title
    }

    /** Nach dem eigenen Auflegen meldet Android noch kurz ein Gespräch. */
    private fun phoneBusy(): Boolean = when (appContext.getSystemService(AudioManager::class.java).mode) {
        AudioManager.MODE_IN_CALL -> true
        AudioManager.MODE_IN_COMMUNICATION -> SystemClock.elapsedRealtime() - callEnded > 5_000
        else -> false
    }

    private fun calling(state: CallState = calls.state.value) = state is CallState.Call && state !is CallState.Ended

    val notifier = Notifier(context, title = { chat ->
        Group.idOf(chat)?.let(store::group)?.name ?: store.contact(chat)?.title ?: chat
    }, hidden = { store.isHidden(it) }, quiet = { settings.isQuiet() }, detail = { settings.notificationDetail.value })

    /** Meldet das Handy zum Wecken an. Nur die echte App setzt das, Tests nicht. */
    var startPush: () -> Unit = {}

    /** Der gerade sichtbare Chat, für den keine Benachrichtigung nötig ist. */
    @Volatile var visibleChat: String? = null

    /** Die eigene Einladung ist gerade zu sehen. Dann geht es ohne Mitteilung in den Chat. */
    @Volatile var showsInvitation = false

    /** Zwischen Lesen und Melden darf nichts gelesen oder gelöscht werden, sonst stünde es danach wieder da. */
    private val notifying = Any()
    private val pushUpload = Mutex()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var leaving: Job? = null

    private val presence = Presence(
        phoneLocked = phoneLocked,
        unlocked = { !isShut(lock.locked.value, settings.lockEnabled.value, deviceSecure()) },
        account = { store.username() != null }, report = client::setPresent,
    )

    private fun tellStatus(now: StatusNow) = client.setOwnStatus(now.status, now.minutes)

    init {
        // Noch vor dem ersten „online“, sonst ginge es trotz „abwesend“ hinaus.
        tellStatus(settings.statusNow())
        scope.launch { settings.followStatus(::tellStatus) }
        scope.launch {
            merge(lock.locked, settings.lockEnabled, store.observeAccount().distinctUntilChanged()).collect { presence.update() }
        }
        scope.launch {
            // Schon gelesen ist zum Beispiel eine zurückgenommene Reaktion. Dafür soll es nicht noch einmal klingeln.
            client.incoming.collect {
                if (store.contact(it.chat)?.request == true) return@collect
                // Gelöschtes verschwindet aus stehenden Mitteilungen, auch bei stummen Chats. Eine neue entsteht dafür nicht.
                if (it.content == Content.Deleted) return@collect refreshNotifications()
                val muted = Group.idOf(it.chat)?.let(store::group)?.muted == true
                if (it.chat != visibleChat && !muted) synchronized(notifying) { notifier.update(it.chat, unread(it.chat), silent = it.read) }
            }
        }
        // Was gemeldet wird, muss es noch geben: Nach dem Löschen des Kontos kann hier noch etwas von vorher ankommen.
        scope.launch {
            client.requests.collect { synchronized(notifying) { if (store.contact(it)?.request == true) notifier.showRequest(it) } }
        }
        scope.launch {
            try {
                client.deleteOrphanedFiles()
            } catch (_: RuntimeException) {
                // Lässt sich etwas nicht lesen, bleibt alles liegen. Beim nächsten Start noch einmal.
            }
        }
        scope.launch {
            // Beim Annehmen noch einmal, denn erst dann darf der Dienst ans Mikrofon.
            calls.state.distinctUntilChangedBy { if (it is CallState.Call && calling(it)) it.id to (it is CallState.Incoming) else null }
                .dropWhile { !calling(it) }.collect {
                    // Ohne Dienst steht die Mitteilung für sich, dann hört sie nur so auf zu klingeln.
                    if (it !is CallState.Incoming) appContext.getSystemService(NotificationManager::class.java).cancel(CallNotifications.RINGING_ID)
                    if (it !is CallState.Call || !calling(it)) return@collect onCallOver()
                    // Das Konto ist inzwischen gelöscht.
                    if (store.username() == null) return@collect calls.hangUp(it.id)
                    holdForCall()
                    showCall(it)
                }
        }
        scope.launch {
            calls.state.map(::calling).distinctUntilChanged().collectLatest { if (it) CallNetwork.watch(appContext, calls::setMobile) }
        }
        scope.launch {
            calls.state.collectLatest {
                if (it !is CallState.Ended) return@collectLatest
                delay(if (it.rang) 4_000 else 10_000)
                calls.dismiss()
            }
        }
        scope.launch {
            client.joined.collect {
                synchronized(notifying) {
                    if (showsInvitation) notifier.clearRequest(it) else if (store.contact(it) != null) notifier.showJoined(it)
                }
            }
        }
        scope.launch {
            client.connection.collect { if (it == ConnectionState.ONLINE) uploadPushToken() }
        }
        scope.launch {
            // Der Server hat die Kennung nicht (mehr), zum Beispiel weil Google sie für ungültig hielt.
            client.drained.collect { pushRegistered ->
                if (!pushRegistered) {
                    settings.uploadedPushToken = ""
                    uploadPushToken()
                }
            }
        }
        scope.launch {
            store.observeNextExpiry().collectLatest { next ->
                if (next == null) return@collectLatest
                ExpiryWorker.schedule(appContext, next - System.currentTimeMillis())
                // In kurzen Schritten, denn im Tiefschlaf des Handys bleibt delay() stehen.
                while (next > System.currentTimeMillis()) {
                    delay((next - System.currentTimeMillis()).coerceIn(1, 60_000))
                }
                deleteExpired()
            }
        }
        val unlocked = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                scope.launch {
                    // Beim Sichtbarwerden galt das Handy vielleicht noch als gesperrt.
                    presence.update()
                    refreshNotifications()
                    checkReminders()
                }
            }
        }
        ContextCompat.registerReceiver(
            appContext, unlocked, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun unread(chat: String): List<StoredMessage> {
        val now = System.currentTimeMillis()
        return (store.visibleMessages(chat, now) + store.visibleReactions(chat, now))
            .filter { !it.outgoing && !it.read }.sortedBy { it.timestamp }
    }

    // --- Treffen ---

    /** Stellt den Wecker für die nächste Erinnerung. Nur die echte App setzt das, Tests nicht. */
    var setAlarm: (Long?) -> Unit = {}

    /** Plant die Erinnerungen neu, sobald sich an den Treffen oder daran, wer sichtbar ist, etwas ändert. */
    fun watchMeetings() {
        scope.launch { combine(store.observeMeetings(), settings.meetingReminders) { _, _ -> }.collect { checkReminders() } }
    }

    fun checkReminders(now: Long = System.currentTimeMillis()) = synchronized(notifying) {
        val calendar = calendarNow(store.meetings(), now, ZoneId.systemDefault())
        // Wurde die Uhr zurückgestellt, liegt das letzte Nachsehen in der Zukunft.
        val reminders = remindersNow(calendar, settings.remindersChecked.coerceAtMost(now), now)
        settings.remindersChecked = now
        val on = settings.meetingReminders.value && store.username() != null
        val valid = if (on) calendar.all.filter { it.own == true && it.meeting.at > now } else emptyList()
        notifier.showReminders(
            valid, if (on) reminders.due else emptyList(), { plan -> Group.idOf(plan.chat)?.let(store::group)?.muted == true },
            { plan -> store.messages(plan.chat).any { it.id == plan.id && it.content?.expiresAfter != null } },
        )
        setAlarm(reminders.next.takeIf { on })
    }

    /** Jede Minute, denn mit der Zeit ändert sich auch ohne neue Nachricht, was ansteht. */
    private fun minutes(): Flow<Long> = flow {
        while (true) {
            val now = System.currentTimeMillis()
            emit(now)
            delay(60_000 - now % 60_000)
        }
    }

    fun observeCalendar(): Flow<CalendarNow> =
        combine(store.observeMeetings(), minutes()) { data, now -> calendarNow(data, now, ZoneId.systemDefault()) }.flowOn(Dispatchers.IO)

    fun observeNews(): Flow<List<News>> = combine(store.observeMeetings(), store.observeMoments(), settings.newsLooked, minutes()) { data, moments, looked, now ->
        newsNow(data, store.missedCalls(now - NEWS_MILLIS), moments.others.filter { !it.seen }.map { Triple(it.id, it.owner, it.receivedAt) }, looked.coerceAtMost(now), now)
    }.flowOn(Dispatchers.IO)

    /** Wie im Chat gilt der Vorschlag damit als gelesen, also verschwindet auch seine Mitteilung. */
    fun answerMeeting(chat: String, id: String, going: Boolean?) {
        client.answerMeeting(chat, id, going)
        refreshNotifications()
    }

    private fun refreshNotifications() = synchronized(notifying) { notifier.refresh(::unread) }
    private fun clearNotification(chat: String) = synchronized(notifying) { notifier.update(chat, emptyList()) }

    /** Löscht, was abgelaufen ist, auch die Mitteilungen dazu. */
    fun deleteExpired() {
        VideoPreparer.removeLeftovers(appContext)
        client.deleteExpired()
        // Nie Geöffnetes soll auch vom Server verschwinden, ohne dass jemand die App öffnet.
        if (client.discardsWaiting()) FetchWorker.schedule(appContext)
        refreshNotifications()
    }

    fun markRead(chat: String) {
        client.markRead(chat)
        clearNotification(chat)
    }

    var stopPush: () -> Unit = {}

    fun deleteChat(chat: String) {
        client.deleteChat(chat)
        Group.idOf(chat)?.let { if (store.group(it) == null) wallpapers.set(chat, null) }
        clearNotification(chat)
    }

    // --- Anfragen ---

    suspend fun addContact(code: ScannedCode): Contact = client.addContact(code).also { notifier.clearRequest(it.username) }

    fun acceptRequest(username: String) {
        client.acceptRequest(username)
        notifier.clearRequest(username)
    }

    suspend fun declineRequest(username: String) {
        client.declineRequest(username)
        notifier.clearRequest(username)
    }

    // --- versteckte Chats ---

    /** [code] legt beim ersten Mal den Geheimcode fest. */
    fun hide(chat: String, code: String?) {
        if (code != null) store.saveHiddenCode(code)
        check(store.hasHiddenCode()) { "no code" }
        client.setHidden(chat, true)
        // Eine noch stehende Mitteilung soll Name und Text verlieren.
        refreshNotifications()
    }

    fun unhide(chat: String) = client.setHidden(chat, false)

    /** Für einen vergessenen Geheimcode. */
    fun deleteHidden() {
        door.close()
        val groups = store.groups().filter { it.hidden }.map { it.chat }
        val gone = groups + store.contacts().filter { it.hidden }.map { it.username }
        client.deleteHidden()
        for (chat in gone) {
            wallpapers.set(chat, null)
            clearNotification(chat)
        }
    }

    fun declineGroup(id: String) {
        client.declineGroup(id)
        clearNotification(Group(id, "", emptyList(), "", 1).chat)
    }

    /** Scheitert der Server, bleibt alles, wie es war, und die App verbindet sich wieder. */
    suspend fun deleteAccount() {
        disconnect()
        try {
            client.deleteAccount()
        } catch (e: Exception) {
            connect()
            throw e
        }
        forget()
    }

    /** Nach einer Sperre: nur dieses Handy leeren, auf dem Server gibt es das Konto nicht mehr. */
    fun resetAccount() {
        disconnect()
        client.resetLocal()
        forget()
    }

    // --- Sicherung ---

    /** Schreibt alles mit dem gespeicherten Code und liest es zur Probe wieder ein. */
    fun backup(write: () -> OutputStream, read: () -> InputStream) = file {
        val code = checkNotNull(store.backupCode()) { "no code" }
        backups.write(write(), code, wallpapers.export())
        try {
            settings.setLastBackup(backups.check(read(), code).created)
        } catch (e: BackupUnreadableException) {
            throw BackupFileException(e)
        }
    }

    /** Danach fehlt noch [KumpelfunkClient.restoreAccount]. */
    fun restore(code: String, read: () -> InputStream) = file {
        val restored = backups.restore(read(), code)
        wallpapers.import(restored.extras)
        settings.setLastBackup(restored.info.created)
    }

    fun cancelRestore() {
        client.resetLocal()
        forget()
    }

    /** Sonst sähe ein Fehler am Speicherort aus wie fehlendes Netz. */
    private fun <T> file(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw BackupFileException(e)
    } catch (e: SecurityException) {
        throw BackupFileException(e)
    }

    private fun forget() {
        loads.stop()
        door.close()
        settings.setLastBackup(0)
        settings.setBackupReminder(false)
        settings.setNewsLooked(0)
        settings.remindersChecked = 0
        setAlarm(null)
        settings.setBackupSnooze(0)
        settings.setOwnStatus(OwnStatus.AUTO)
        wallpapers.clear()
        clearSharedCodes(appContext)
        stopPush()
        FetchWorker.stopPolling(appContext)
        settings.pushToken = ""
        settings.uploadedPushToken = ""
        pushBlockedState.value = false
        (calls.state.value as? CallState.Call)?.let { calls.hangUp(it.id) }
        // Der Speicher ist schon leer. Wer danach an der Reihe ist, findet nichts mehr zu melden.
        synchronized(notifying) { notifier.clearAll() }
    }

    /** Verbindet, sobald ein Konto da ist. Mehrfache Aufrufe schaden nicht. */
    @Synchronized
    fun connect() {
        if (store.username() == null) return
        startPush()
        if (connection?.isActive != true) connection = scope.launch { client.run() }
    }

    @Synchronized
    fun restartConnection() {
        disconnect()
        connect()
    }

    @Synchronized
    fun disconnect() {
        connection?.cancel()
        connection = null
    }

    /** Solange die App verbunden ist: Nach einem Netzwechsel sofort neu verbinden statt auf den Abriss zu warten. */
    @Synchronized
    private fun watchNetwork(watch: Boolean) {
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
        if (watch == (networkCallback != null)) return
        if (!watch) {
            networkCallback?.let(manager::unregisterNetworkCallback)
            networkCallback = null
            return
        }
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            private var first = true

            /** Kommt beim Anmelden sofort einmal für das vorhandene Netz. */
            override fun onAvailable(network: Network) { if (first) first = false else client.networkChanged() }
            override fun onLost(network: Network) { first = false }
        }.also(manager::registerDefaultNetworkCallback)
    }

    /** Während eines Anrufs bleibt die Verbindung bestehen, auch wenn man die App nicht sieht. */
    @Synchronized
    private fun holdForCall() {
        leaving?.cancel()
        watchNetwork(true)
        connect()
    }

    @Synchronized
    private fun onCallOver() {
        callEnded = SystemClock.elapsedRealtime()
        if (!appVisible) setVisible(false)
    }

    @Volatile private var appVisible = false

    /** Verbunden bleibt die App nur, solange man sie sieht und kurz danach. Den Rest erledigt der Weckruf. */
    @Synchronized
    fun setVisible(visible: Boolean, lingerMillis: Long = 30_000) {
        appVisible = visible
        // „Nicht stören“ kann im Tiefschlaf abgelaufen sein.
        if (visible) settings.isQuiet()
        // Beim Verlassen steht die Verbindung noch, so geht „zuletzt online“ noch hinaus.
        presence.setVisible(visible)
        leaving?.cancel()
        leaving = scope.launch {
            if (visible) {
                deleteExpired()
                watchNetwork(true)
                return@launch connect()
            }
            delay(lingerMillis)
            calls.state.first { !calling(it) }
            synchronized(this@AppContainer) {
                // Gerade in diesem Augenblick kann ein Anruf begonnen haben.
                if (calling()) return@launch
                watchNetwork(false)
                disconnect()
            }
            if (store.outbox().isNotEmpty() || client.moments.discardsWaiting() || client.discardsWaiting()) FetchWorker.schedule(appContext)
        }
    }

    /**
     * Zweiter Anstoß nach dem Entsperren des Handys, falls der Rundruf dazu ausbleibt. Prüft nur nach: Was [setVisible]
     * nicht gemeldet hat, wird dadurch nicht sichtbar.
     */
    fun checkPresence() = presence.update()

    /** Google hat geweckt. false, wenn gerade nichts abgeholt werden konnte. */
    suspend fun onWake(): Boolean {
        val account = store.accountId() ?: return true
        if (client.fetchOnce(WAKE_TIMEOUT)) return true
        synchronized(notifying) {
            // Beim Abholen gelöscht: Dann wartet nichts mehr.
            if (store.accountId() != account) return true
            notifier.showGeneric()
        }
        FetchWorker.schedule(appContext)
        return false
    }

    private val pushBlockedState = MutableStateFlow(false)

    /** Das Handy lässt sich nicht wecken, meist wegen eines Werbefilters. */
    val pushBlocked: StateFlow<Boolean> = pushBlockedState.asStateFlow()

    fun onPushUnavailable() {
        if (settings.pushToken.isNotEmpty()) return
        pushBlockedState.value = true
        FetchWorker.startPolling(appContext)
    }

    fun onPushToken(token: String) {
        pushBlockedState.value = false
        FetchWorker.stopPolling(appContext)
        settings.pushToken = token
        scope.launch { uploadPushToken() }
    }

    /** Klappt es nicht, wird es bei der nächsten Verbindung wiederholt. */
    private suspend fun uploadPushToken() = pushUpload.withLock {
        val token = settings.pushToken
        val state = store.accountId() + "|" + token
        if (token.isEmpty() || store.accountId() == null || settings.uploadedPushToken == state) return@withLock
        try {
            client.setPushToken(token)
            settings.uploadedPushToken = state
        } catch (_: IOException) {
        } catch (_: ApiRejected) {
        }
    }

    private companion object {
        /** Android lässt einem geweckten Handy ungefähr 20 Sekunden. */
        val WAKE_TIMEOUT = 15.seconds
    }
}
