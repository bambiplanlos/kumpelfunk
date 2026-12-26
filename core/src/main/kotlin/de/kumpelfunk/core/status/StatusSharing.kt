package de.kumpelfunk.core.status

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.KumpelfunkStore
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.WireJson
import java.security.SecureRandom
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** Was man selbst einstellt. AUTO heißt: online, solange die App offen ist, danach zuletzt online. */
enum class OwnStatus { AUTO, AWAY, QUIET }

/** Was man von einem Kontakt sieht. [hours] zählt nur bei LAST_SEEN, 0 heißt weniger als eine Stunde. */
data class SeenStatus(val kind: StatusKind, val hours: Int)

/**
 * Wer welchen Status bekommt und sieht. Jede Prüfung steht in derselben Transaktion wie das, was sie erlaubt.
 * Zettel und ihre Rücknahme verschickt nur [serve], also nacheinander: Eine Rücknahme überholt nie den Zettel davor.
 * [elapsed] läuft gleichmäßig, auch wenn jemand die Uhr verstellt.
 */
internal class StatusSharing(
    private val store: KumpelfunkStore, private val clock: Clock, private val elapsed: () -> Long, private val tickMillis: Long,
    private val canCall: (Contact) -> Boolean, private val enqueue: (to: String, key: Content.StatusKey) -> Unit,
) {
    private class Own(val status: OwnStatus, val until: Long?)

    /** Letzter „abwesend“- oder „nicht stören“-Zettel. Gespeichert, sonst verriete jeder Start der App einen neuen. */
    @Serializable
    private class Sent(val kind: StatusKind, val until: Long?, val at: Long)

    private class Seen(val slip: StatusSlip, val since: Long)

    @Volatile private var own: Own? = null
    @Volatile private var present = false
    @Volatile private var leftAt = 0L

    /** Wer in dieser Sitzung zuletzt wann „online“ bekam. */
    private val online = ConcurrentHashMap<String, Long>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Nachfragen dieser Verbindung, und ob der Server sie schon beantwortet hat. */
    private val probes = ConcurrentHashMap<String, Boolean>()

    /** Nur mit Sperre benutzen, und darin nie den Speicher fragen, der hat seine eigene. */
    private val seen = HashMap<String, Seen>()
    private val shown = MutableStateFlow<Map<String, SeenStatus>>(emptyMap())
    val statuses: StateFlow<Map<String, SeenStatus>> = shown.asStateFlow()

    /** Ob seit dem letzten Durchgang von [settle] jemand dazugekommen sein kann. */
    private val due = AtomicBoolean(true)

    fun wake() { wake.trySend(Unit) }

    // --- wer darf ---

    private fun reachable(contact: Contact?) = contact != null && canCall(contact) && !contact.hidden
    private fun reachable(name: String) = reachable(store.contact(name))

    /**
     * Ob man ihm geschrieben oder ihn angerufen hat. Das Profilbild zählt nicht, bis 1.17.1 ging es auch mit einer Reaktion hinaus.
     * Laufen danach alle Nachrichten ab, bleibt es beim Teilen, bis man es ausschaltet. Danach zählt, was noch da ist.
     */
    private fun written(contact: Contact) = store.hasContacted(contact.username)
    private fun written(name: String) = store.contact(name)?.let(::written) == true

    /** Ob eine Absprache noch auf das Senden wartet. */
    private fun waiting(name: String) = store.hasOutgoing(CHAT + name)

    // --- Absprache ---

    fun setSharing(on: Boolean) {
        store.transaction {
            if (store.statusSharing() == on) return@transaction
            store.saveStatusSharing(on)
            if (on) return@transaction
            for (name in store.statusNames()) {
                var lost = false
                val keys = keys(name) { lost = true }
                revoke(name)
                // Bei unlesbarem Eintrag ist unbekannt, ob der Kontakt einen Schlüssel hat. Dann bekommt er die Absage.
                if (reachable(name) && (keys?.own != null || lost && written(name))) enqueue(name, Content.StatusKey())
            }
            store.saveStatusSent(null)
        }
        if (on) {
            // Bleibt vorgemerkt, falls hier etwas scheitert.
            unsettled()
            settle()
        } else publish { it.clear() }
        wake()
    }

    /** Vor jeder Verbindung und wenn jemand den Status jetzt vielleicht bekommen darf. Danach den Postausgang wecken. */
    fun unsettled() = due.set(true)

    /** Nach einer eigenen Nachricht oder einem eigenen Anruf. Wer schon einen Schlüssel hat, ist kein Anlass. */
    fun wrote(name: String) {
        // Lässt sich der Eintrag nicht lesen, klärt das der Durchgang. Die Nachricht hält es nicht auf.
        val settled = alone { !store.statusSharing() || !reachable(name) || store.statusKeys(name)?.own != null }
        if (settled != true) unsettled()
    }

    /** [settle] liest alle Kontakte, deshalb nur mit Anlass. Scheitert dabei etwas, ist es beim nächsten Mal wieder dran. */
    fun settleIfDue() {
        if (!due.get()) return
        // Wartet auf eine laufende Transaktion. Der Anlass darin zählt sonst schon, bevor zu lesen ist, was sie geändert hat.
        store.transaction { due.set(false) }
        var complete = false
        try {
            complete = settle()
        } finally {
            if (!complete) unsettled()
        }
    }

    /**
     * Nimmt denen den Status, die ihn nicht mehr haben dürfen, und bietet ihn neuen an. Sonst passiert nichts.
     * false, wenn es bei einem Kontakt nicht ging.
     */
    fun settle(): Boolean {
        val known = allKeys().associateBy { it.username }
        val sharing = store.statusSharing()
        if (known.isEmpty() && !sharing) return true
        val contacts = store.contacts().associateBy { it.username }
        var complete = true
        fun each(block: () -> Unit) { if (alone { block(); true } == null) complete = false }
        for (name in known.keys) if (!reachable(contacts[name])) each { check(name) }
        if (!sharing) return complete
        for (contact in contacts.values) each {
            if (known[contact.username]?.own == null && reachable(contact) && written(contact)) offer(contact.username)
        }
        return complete
    }

    /** Ein Fehler bei einem Kontakt darf die anderen nicht aufhalten. */
    private fun <T> alone(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        null
    }

    // --- Einträge lesen ---

    /**
     * Der einzige Weg zu einem Eintrag. Lässt er sich nicht lesen, wird er verworfen, statt das Verstecken, Löschen
     * oder Senden mit sich zurückzurollen, in dessen Transaktion gefragt wurde. Abgefangen ist nur das Lesen. Ob der
     * Fehler am Eintrag oder an der Datenbank liegt, lässt sich dabei nicht unterscheiden. [account] wie bei
     * [discard], [lost] läuft, wenn der Eintrag verworfen wird.
     */
    private fun keys(name: String, account: String? = null, lost: () -> Unit = {}): StatusKeys? = try {
        store.statusKeys(name)
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        discard(name, account, lost)
    }

    private fun allKeys(): List<StatusKeys> = store.statusNames().mapNotNull { keys(it) }

    /**
     * Im Zweifel wird nichts geteilt: Beide Schlüssel sind weg, neue gibt es erst durch eine neue Absprache. Ob und wo
     * ein Zettel liegt, weiß jetzt niemand mehr, also folgt eine Rücknahme an [account], ohne Angabe an die jetzige
     * Kontonummer. Liegt er woanders, verfällt er beim Server nach 24 Stunden.
     */
    private fun discard(name: String, account: String?, lost: () -> Unit): StatusKeys? = store.transaction {
        // Noch einmal lesen: Ein vorübergehender Fehler darf keinen gültigen Eintrag kosten.
        try {
            return@transaction store.statusKeys(name)
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            lost()
        }
        val drop = account ?: store.contact(name)?.accountId
        val left = drop?.let { StatusKeys(name, null, 0, null, 0, it) }
        if (left == null) store.deleteStatusKeys(name) else store.saveStatusKeys(left)
        store.deleteMessages(CHAT + name)
        forgetSent(name)
        publish { it.remove(name) }
        unsettled()
        wake()
        left
    }

    /** Immer ein neuer Schlüssel. Seinen hat das Gegenüber vielleicht schon geschickt, als er hier noch nicht zählte. */
    private fun offer(name: String) = store.transaction {
        val keys = keys(name)
        if (!store.statusSharing() || keys?.own != null || !reachable(name) || !written(name)) return@transaction
        val key = ByteArray(KEY).also(random::nextBytes)
        store.saveStatusKeys(StatusKeys(name, key, 0, keys?.theirs, keys?.theirNumber ?: 0, keys?.dropAccount))
        store.deleteMessages(CHAT + name)
        enqueue(name, Content.StatusKey(key, ask = true))
    }

    /** Nach jeder Änderung an einem Kontakt. Wer nichts mehr bekommen darf, erfährt davon nichts. */
    fun check(name: String) {
        if (reachable(name) || !holds(name)) return
        store.transaction { if (!reachable(name)) revoke(name) }
        wake()
    }

    private fun holds(name: String, account: String? = null) =
        keys(name, account)?.let { it.own != null || it.theirs != null } == true || waiting(name)

    /** Ohne eigene Nachricht im Chat ist es wieder, als hätte man nie geschrieben. */
    fun chatDeleted(name: String) {
        if (keys(name)?.own == null) return
        store.transaction { if (!written(name)) revoke(name) }
        wake()
    }

    /**
     * Das Gegenüber hat ein neues Handy. Was für das alte galt, gilt nicht mehr. Beim Kontakt steht schon die neue
     * Kontonummer, der letzte Zettel liegt aber noch unter [accountBefore].
     */
    fun newDevice(name: String, accountBefore: String?) {
        if (!holds(name, accountBefore)) return
        store.transaction {
            val before = keys(name, accountBefore)?.own != null
            revoke(name, accountBefore)
            if (before && store.statusSharing() && reachable(name)) {
                val key = ByteArray(KEY).also(random::nextBytes)
                store.saveStatusKeys(StatusKeys(name, key, 0, null, 0, keys(name)?.dropAccount))
                enqueue(name, Content.StatusKey(key, ask = true))
            }
        }
        wake()
    }

    /** Vergisst Schlüssel, Wartendes und den fremden Status. War je ein Zettel unterwegs, folgt seine Rücknahme. */
    fun revoke(name: String, account: String? = store.contact(name)?.accountId) = store.transaction {
        store.deleteMessages(CHAT + name)
        keys(name, account)?.let { keys ->
            val drop = toDrop(keys, account)
            if (drop == null) store.deleteStatusKeys(name) else store.saveStatusKeys(StatusKeys(name, null, 0, null, 0, drop))
        }
        forgetSent(name)
        publish { it.remove(name) }
        // Darf er ihn weiter bekommen, etwa mit neuem Schlüssel, braucht er ein neues Angebot.
        unsettled()
    }

    /** Wo noch ein Zettel unter dem bisherigen Schlüssel liegen kann. */
    private fun toDrop(keys: StatusKeys, account: String?) = if (keys.ownNumber > 0) account ?: keys.dropAccount else keys.dropAccount

    /** Darf eine wartende Absprache noch hinaus? Fragt [KumpelfunkStore] noch einmal, denn sie kann lange gewartet haben. */
    fun stillValid(to: String, key: Content.StatusKey): Boolean {
        // Die Rücknahme stimmt auch ohne lesbaren Eintrag. Verworfen wird er hier nicht, das nähme sie mit.
        if (key.key == null) return reachable(to) && alone { store.statusKeys(to)?.own } == null
        val own = keys(to)?.own
        return reachable(to) && store.statusSharing() && own.contentEquals(key.key)
    }

    /** [cameUnder] ist der Schlüssel, unter dem die Nachricht wirklich kam. Es zählt nur der bestätigte. */
    fun receiveKey(from: String, message: Content.StatusKey, cameUnder: ByteArray) {
        store.transaction {
            // Kein Kontakt, Anfrage, versteckt, blockiert, ungeklärter Schlüssel oder selbst aus: still verwerfen.
            if (!store.statusSharing() || !reachable(from) || !confirmed(from, cameUnder)) return@transaction
            val before = keys(from) ?: StatusKeys(from, null, 0, null, 0, null)
            val key = message.key
            if (key != null && key.size != KEY) return@transaction
            val same = key != null && key.contentEquals(before.theirs)
            if (key == null && before.own == null && before.dropAccount == null) store.deleteStatusKeys(from)
            else store.saveStatusKeys(
                StatusKeys(from, before.own, before.ownNumber, key, if (same) before.theirNumber else 0, before.dropAccount),
            )
            if (!same) publish { it.remove(from) }
            // Hat er alles neu, fehlt ihm auch der letzte Zettel.
            if (!same || message.ask) forgetSent(from)
            // Wer fragt, hat die letzte Nummer vergessen. Unter dem alten Schlüssel gälten alte Zettel dort wieder,
            // also gibt es immer einen neuen. Die Antwort fragt selbst nicht, damit endet es.
            if (key != null && message.ask && before.own != null) {
                val fresh = ByteArray(KEY).also(random::nextBytes)
                store.saveStatusKeys(StatusKeys(from, fresh, 0, key, if (same) before.theirNumber else 0, toDrop(before, store.contact(from)?.accountId)))
                store.deleteMessages(CHAT + from)
                enqueue(from, Content.StatusKey(fresh))
            }
        }
        wake()
    }

    private fun confirmed(name: String, key: ByteArray) =
        store.contact(name)?.let { it.pendingIdentityKey == null && key.contentEquals(it.identityKey) } == true

    // --- eigener Status ---

    fun setOwn(status: OwnStatus, validMinutes: Int?) {
        require(validMinutes == null || validMinutes > 0) { "invalid duration" }
        own = Own(status, validMinutes?.let { clock.millis() + it * MINUTE })
        wake()
    }

    fun setPresent(present: Boolean) {
        if (this.present && !present) leftAt = elapsed()
        this.present = present
        if (present) refresh()
        wake()
    }

    /**
     * Läuft je Verbindung, sobald der Server gemeldet hat, dass er Zettel kennt. Beim Abholen im Hintergrund
     * ([background]) geht nur hinaus, was einen Zettel zurücknimmt.
     */
    suspend fun serve(background: Boolean, send: suspend (ClientFrame) -> Unit) {
        val dropped = HashMap<String, Dropped>()
        probes.clear()
        var asked = false
        // Was auf der alten Verbindung verloren ging, soll nicht bis zum nächsten Takt fehlen.
        if (!background && present) online.clear()
        while (true) {
            try {
                takeBack(dropped, send)
                if (background && dropped.isEmpty()) return
                if (!background) {
                    if (!asked && present && store.statusSharing()) {
                        send(ClientFrame.WantSlips)
                        asked = true
                    }
                    hand(dropped, send)
                }
            } catch (e: Exception) {
                // Der Status darf die Verbindung nie stören. Beim nächsten Takt noch einmal.
                currentCoroutineContext().ensureActive()
            }
            withTimeoutOrNull(tickMillis) { wake.receive() }
        }
    }

    /** Rücknahme auf dieser Verbindung, und die Nachfrage, die danach hinausging. */
    private class Dropped(val account: String, val probe: String)

    /**
     * Eine Rücknahme hat keine Quittung. Der Server bearbeitet aber alles der Reihe nach und antwortet auf jeden Umschlag:
     * Weist er den an niemanden ab, der danach hinausging, kam auch die Rücknahme an. Zeit beweist nichts, denn im
     * Tiefschlaf bemerkt niemand eine tote Leitung.
     */
    private suspend fun takeBack(dropped: MutableMap<String, Dropped>, send: suspend (ClientFrame) -> Unit) {
        val probe = UUID.randomUUID().toString()
        val sent = HashMap<String, Dropped>()
        for (keys in allKeys()) {
            val name = keys.username
            val account = keys.dropAccount ?: continue
            val before = dropped[name]
            if (before?.account != account) {
                send(ClientFrame.DropSlip(account))
                sent[name] = Dropped(account, probe)
            } else if (probes[before.probe] == true) {
                alone { forgetDrop(name, account) }
                dropped.remove(name)
            }
        }
        // Eine Nachfrage gilt für alle Rücknahmen derselben Runde. Erst wenn sie beantwortet ist und keine mehr wartet, ist sie verbraucht.
        val needed = dropped.values.map { it.probe }.toSet()
        probes.entries.removeIf { it.value && it.key !in needed }
        if (sent.isEmpty()) return
        probes[probe] = false
        send(ClientFrame.Send(probe, "", "", 0, ByteArray(0), quiet = true))
        dropped += sent
    }

    private fun forgetDrop(name: String, account: String) = store.transaction {
        val now = keys(name)?.takeIf { it.dropAccount == account } ?: return@transaction
        if (now.own == null && now.theirs == null) store.deleteStatusKeys(name)
        else store.saveStatusKeys(StatusKeys(name, now.own, now.ownNumber, now.theirs, now.theirNumber, null))
    }

    /** true, wenn der Server damit eine Nachfrage beantwortet hat. Welche Antwort es ist, zählt nicht. */
    fun answered(id: String): Boolean {
        if (probes.replace(id, true) == null) return false
        wake()
        return true
    }

    private suspend fun hand(dropped: MutableMap<String, Dropped>, send: suspend (ClientFrame) -> Unit) {
        if (!store.statusSharing()) return
        val sent = sent()
        // Gemischt, damit die Reihenfolge nichts über die Kontakte sagt.
        for (keys in allKeys().shuffled(random)) {
            val name = keys.username
            if (keys.own == null || keys.theirs == null || due(name, sent) == null) continue
            val slip = alone { seal(name) } ?: continue
            // Ein neuer Zettel ersetzt beim Server den alten. Wird er zurückgenommen, zählt das neu.
            dropped.remove(name)
            try {
                send(slip)
            } catch (e: Exception) {
                forgetSent(name)
                throw e
            }
        }
    }

    /** Prüft alles noch einmal, direkt danach geht der Zettel hinaus. */
    private fun seal(name: String): ClientFrame.Slip? = store.transaction {
        val keys = keys(name) ?: return@transaction null
        val key = keys.own ?: return@transaction null
        if (keys.theirs == null || !store.statusSharing() || !reachable(name)) return@transaction null
        // Solange die eigene Absprache noch wartet, könnte niemand den Zettel lesen.
        if (waiting(name)) return@transaction null
        val account = store.contact(name)?.accountId ?: return@transaction null
        val me = store.username() ?: return@transaction null
        val sent = sent()
        val (kind, minutes) = due(name, sent) ?: return@transaction null
        val number = keys.ownNumber + 1 + random.nextInt(MAX_STEP)
        store.saveStatusKeys(StatusKeys(name, key, number, keys.theirs, keys.theirNumber, keys.dropAccount?.takeIf { it != account }))
        when (kind) {
            StatusKind.ONLINE, StatusKind.LAST_SEEN -> {
                if (name in sent) saveSent(sent - name)
                if (kind == StatusKind.ONLINE) online[name] = elapsed() else online.remove(name)
            }
            StatusKind.AWAY, StatusKind.QUIET -> {
                online.remove(name)
                saveSent(sent + (name to Sent(kind, own?.until, clock.millis())))
            }
        }
        ClientFrame.Slip(name, account, StatusSlip(kind, number, minutes).seal(key, me, name))
    }

    /** Was diesem Kontakt jetzt zu schicken ist und wie viele Minuten es gilt. null, wenn nichts. */
    private fun due(name: String, sent: Map<String, Sent>): Pair<StatusKind, Int>? {
        val own = own ?: return null
        if (own.status == OwnStatus.AUTO) {
            val last = online[name]
            if (present) return if (last == null || elapsed() - last >= RENEW_MILLIS) StatusKind.ONLINE to ONLINE_MINUTES else null
            // Kommt die Verbindung erst später wieder, stimmte „gerade eben“ nicht mehr. Dann läuft „online“ von selbst ab.
            return if (last != null && elapsed() - leftAt < MINUTE) StatusKind.LAST_SEEN to 0 else null
        }
        val kind = if (own.status == OwnStatus.AWAY) StatusKind.AWAY else StatusKind.QUIET
        val now = clock.millis()
        // Abgelaufen. Was dann gilt, sagt die App mit [setOwn].
        if (own.until != null && own.until <= now) return null
        val last = sent[name]
        if (last != null && last.kind == kind && sameEnd(last.until, own.until) && now - last.at in 0 until AGAIN_MILLIS) return null
        return kind to (own.until?.let { ((it - now + MINUTE - 1) / MINUTE).toInt() } ?: 0)
    }

    /** Nach einem Neustart nennt die App die Restdauer in ganzen Minuten. */
    private fun sameEnd(a: Long?, b: Long?) = if (a == null || b == null) a == b else abs(a - b) <= 2 * MINUTE

    /** Ein unlesbarer Vermerk ist wie keiner: Dann geht ein Zettel eher einmal zu viel hinaus. */
    private fun sent(): Map<String, Sent> =
        store.statusSent()?.let { alone { WireJson.decodeFromString(SENT, it.decodeToString()) } }.orEmpty()

    private fun saveSent(sent: Map<String, Sent>) =
        store.saveStatusSent(if (sent.isEmpty()) null else WireJson.encodeToString(SENT, sent).toByteArray())

    private fun forgetSent(name: String) = store.transaction {
        online.remove(name)
        val sent = sent()
        if (name in sent) saveSent(sent - name)
    }

    // --- fremder Status ---

    fun receiveSlip(from: String, body: ByteArray, age: Long) = store.transaction {
        val keys = keys(from) ?: return@transaction
        val theirs = keys.theirs ?: return@transaction
        if (!shows(from)) return@transaction
        val slip = StatusSlip.open(body, theirs, from, store.username() ?: return@transaction) ?: return@transaction
        // Ein alter Zettel kommt nicht zurück, auch wenn der Server ihn noch einmal schickt.
        if (slip.number <= keys.theirNumber) return@transaction
        store.saveStatusKeys(StatusKeys(from, keys.own, keys.ownNumber, theirs, slip.number, keys.dropAccount))
        publish { it[from] = Seen(slip, elapsed() - age.coerceAtLeast(0)) }
    }

    private fun shows(name: String) =
        store.statusSharing() && reachable(name) && keys(name)?.let { it.own != null && it.theirs != null } == true

    /** Lässt fremden Status altern, auch ohne Verbindung. */
    suspend fun keepCurrent() {
        while (true) {
            try {
                refresh()
            } catch (_: RuntimeException) {
                // Beim nächsten Takt noch einmal.
            }
            delay(tickMillis)
        }
    }

    private fun refresh() {
        val gone = synchronized(seen) { seen.keys.toList() }.filterNot(::shows)
        publish { it.keys.removeAll(gone.toSet()) }
    }

    private fun publish(change: (MutableMap<String, Seen>) -> Unit) = synchronized(seen) {
        change(seen)
        val now = elapsed()
        val visible = seen.mapNotNull { (name, one) -> show(one, now)?.let { name to it } }.toMap()
        seen.keys.retainAll(visible.keys)
        shown.value = visible
    }

    private fun show(one: Seen, now: Long): SeenStatus? {
        val age = now - one.since
        val valid = one.slip.validMinutes * MINUTE
        val hours = (age / HOUR).toInt()
        return when {
            age >= DAY -> null
            one.slip.kind == StatusKind.LAST_SEEN -> SeenStatus(StatusKind.LAST_SEEN, hours)
            // „Online“ gilt höchstens fünf Minuten, was auch immer im Zettel steht.
            one.slip.kind == StatusKind.ONLINE ->
                if (age < ONLINE_MINUTES * MINUTE) SeenStatus(StatusKind.ONLINE, 0) else SeenStatus(StatusKind.LAST_SEEN, hours)
            valid in 1..age -> null
            else -> SeenStatus(one.slip.kind, 0)
        }
    }

    /** Für ein gelöschtes Konto. Der Speicher ist dann schon leer. */
    fun reset() {
        online.clear()
        publish { it.clear() }
    }

    companion object {
        /** Unsichtbarer Chat je Kontakt, in dem die Absprache auf das Senden wartet. */
        const val CHAT = "!status:"
        private const val KEY = 32
        private const val MAX_STEP = 1000
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
        private const val DAY = 24 * HOUR
        private const val ONLINE_MINUTES = 5
        private const val RENEW_MILLIS = 4 * MINUTE
        private const val AGAIN_MILLIS = 20 * HOUR
        private val SENT = MapSerializer(String.serializer(), Sent.serializer())
        private val random = SecureRandom()
    }
}
