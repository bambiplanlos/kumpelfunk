package de.kumpelfunk.server

import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.client.ConnectionState
import de.kumpelfunk.core.client.fingerprint
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.Ciphertext
import de.kumpelfunk.core.status.OwnStatus
import de.kumpelfunk.core.status.SeenStatus
import de.kumpelfunk.core.status.StatusKind
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.signalAddress
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ServerFrame
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

class StatusEndToEndTest {
    private val online = SeenStatus(StatusKind.ONLINE, 0)
    private val justNow = SeenStatus(StatusKind.LAST_SEEN, 0)
    private val away = SeenStatus(StatusKind.AWAY, 0)
    private val minute = 60_000L
    private val hour = 60 * minute

    private fun Device.sees(name: String) = client.statuses.value[name]
    private fun Device.shareStatus(status: OwnStatus = OwnStatus.AUTO, present: Boolean = true) {
        client.setOwnStatus(status)
        client.setPresent(present)
        client.setStatusSharing(true)
    }
    private fun Device.pass(millis: Long) { elapsed += millis }

    /** Was an diese Person auf die Leitung ging. Leise Umschläge gibt es nur für die Absprache. */
    private fun Device.agreements(to: String) = api.sent.filterIsInstance<ClientFrame.Send>().filter { it.quiet && it.to == to }
    private fun Device.slips(to: String) = api.sent.filterIsInstance<ClientFrame.Slip>().filter { it.to == to }
    private fun Device.drops() = api.sent.filterIsInstance<ClientFrame.DropSlip>().map { it.toAccountId }.toSet()
    private fun Device.nothingFor(vararg names: String) {
        for (name in names) {
            assertEquals(0, agreements(name).size, "Absprache an $name")
            assertEquals(0, slips(name).size, "Zettel an $name")
        }
    }
    private fun Device.settled() = store.outbox().isEmpty()
    private suspend fun pause(millis: Long = 400) = withContext(Dispatchers.Default) { delay(millis) }

    /** Wie [people], und Anna und die anderen haben sich schon geschrieben. */
    private suspend fun ServerTest.friends(scope: CoroutineScope, vararg names: String): List<Device> {
        val all = people(scope, *names)
        for (other in all.drop(1)) {
            all[0].client.sendText(other.name, "hallo")
            other.client.sendText(all[0].name, "hallo")
        }
        eventually("alle haben sich geschrieben") {
            all.all { it.settled() } && all.drop(1).all { it.texts("anna").size == 1 && all[0].texts(it.name).size == 1 }
        }
        return all
    }

    /** Beide haben den neuesten Schlüssel des anderen, es kommt also keine Antwort mehr nach. */
    private fun agreed(a: Device, b: Device): Boolean {
        fun knows(me: Device, other: Device) =
            me.store.statusKeys(other.name)?.own?.contentEquals(other.store.statusKeys(me.name)?.theirs) == true
        return knows(a, b) && knows(b, a) && a.settled() && b.settled()
    }

    private fun settledNumbers(from: Device, to: Device) =
        from.store.statusKeys(to.name)!!.ownNumber == to.store.statusKeys(from.name)!!.theirNumber

    private suspend fun bothOnline(a: Device, b: Device) =
        eventually("${a.name} und ${b.name} sehen sich") { a.sees(b.name) == online && b.sees(a.name) == online && agreed(a, b) }

    @Test
    fun beideTeilenUndSehenSich() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        for ((me, other) in listOf(anna to "bob", bob to "anna")) {
            assertEquals(2, me.store.messages(other).size, "keine neue Nachricht")
            assertTrue(me.store.reactions(other).isEmpty())
            assertTrue(me.store.reactions("!status:$other").isEmpty(), "kein Schlüssel bleibt im Postausgang")
        }
        bob.client.setPresent(false)
        eventually("zuletzt online") { anna.sees("bob") == justNow }
        assertEquals(online, bob.sees("anna"))
        bob.client.setPresent(true)
        eventually("wieder online") { anna.sees("bob") == online }
        bob.client.setOwnStatus(OwnStatus.AWAY)
        eventually("abwesend") { anna.sees("bob") == away }
    }

    @Test
    fun onlineWirdAlleVierMinutenErneuert() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        val before = anna.slips("bob").size
        anna.pass(4 * minute - 1)
        pause()
        assertEquals(before, anna.slips("bob").size)
        anna.pass(1)
        eventually("erneuert") { anna.slips("bob").size == before + 1 }
        pause()
        assertEquals(before + 1, anna.slips("bob").size)
    }

    @Test
    fun nurEinerTeiltNiemandSiehtEtwas() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        bob.client.setOwnStatus(OwnStatus.AUTO); bob.client.setPresent(true)
        anna.shareStatus()
        eventually("angeboten") { anna.agreements("bob").size == 1 && anna.settled() }
        pause()
        assertTrue(anna.client.statuses.value.isEmpty() && bob.client.statuses.value.isEmpty())
        assertTrue(anna.slips("bob").isEmpty())
        assertNull(bob.store.statusKeys("anna"))
        bob.nothingFor("anna")
        assertFalse(ClientFrame.WantSlips in bob.api.sent)
        bob.client.setStatusSharing(true)
        bothOnline(anna, bob)
    }

    @Test
    fun ausschaltenNimmtDenStatusWeg() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        anna.client.setStatusSharing(false)
        assertTrue(anna.client.statuses.value.isEmpty())
        eventually("weg bei bob") { bob.client.statuses.value.isEmpty() }
        assertNull(anna.store.statusKeys("bob")?.own)
        assertNull(anna.store.statusKeys("bob")?.theirs)
        assertNull(bob.store.statusKeys("anna")!!.theirs)
        val (a, b) = anna.slips("bob").size to bob.slips("anna").size
        anna.pass(hour); bob.pass(hour)
        pause()
        assertEquals(a to b, anna.slips("bob").size to bob.slips("anna").size)
        anna.client.setStatusSharing(true)
        bothOnline(anna, bob)
    }

    @Test
    fun ausUndWiederAnOhneNetzEndetMitTeilen() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        anna.stop()
        anna.client.setStatusSharing(false)
        anna.client.setStatusSharing(true)
        val before = bob.store.statusKeys("anna")!!.theirs!!
        anna.start(scope)
        eventually("neuer Schlüssel") { bob.store.statusKeys("anna")?.theirs?.contentEquals(before) == false }
        bothOnline(anna, bob)
    }

    @Test
    fun blockierterVersteckterFremderGruppenmitgliedBekommenNichts() = e2e { scope ->
        val (anna, bob, uwe) = friends(scope, "anna", "bob", "uwe")
        val eve = device("eve").start(scope)
        // Eve kennt Anna nur aus der Gruppe.
        bob.client.addContact("eve"); eve.client.addContact("bob")
        val chat = bob.client.createGroup("Runde", listOf("anna", "eve"))
        eventually("Gruppe") { anna.group(chat) != null && eve.group(chat) != null }
        anna.client.sendText(chat, "hallo Runde")
        eventually("in der Gruppe") { eve.groupTexts(chat).isNotEmpty() }
        for (one in listOf(anna, bob, uwe, eve)) one.shareStatus()
        // Gegenprobe: Solange sie dürfen, kommt es bei beiden an.
        bothOnline(anna, bob); bothOnline(anna, uwe)
        anna.nothingFor("eve"); eve.nothingFor("anna")

        // Jetzt ist Eve außerdem eine offene Anfrage.
        eve.client.addContact("anna")
        eve.client.sendText("anna", "darf ich?")
        eventually("Anfrage") { anna.store.contact("eve")!!.request && "darf ich?" in anna.texts("eve") }
        anna.client.setBlocked("bob", true)
        anna.client.setHidden("uwe", true)
        assertTrue(anna.client.statuses.value.isEmpty())
        eventually("Ruhe") { anna.settled() && eve.settled() }
        pause()
        anna.api.sent.clear()
        anna.client.setOwnStatus(OwnStatus.AWAY)
        pause()
        anna.client.setOwnStatus(OwnStatus.AUTO)
        anna.pass(10 * minute)
        pause()
        anna.client.setPresent(false)
        pause()
        anna.client.setPresent(true)
        anna.client.setStatusSharing(false)
        anna.client.setStatusSharing(true)
        pause()
        anna.nothingFor("bob", "uwe", "eve")
        assertTrue(anna.client.statuses.value.isEmpty())
        // Gegenprobe: Es läuft noch alles.
        anna.client.setHidden("uwe", false)
        eventually("uwe wieder") { uwe.sees("anna") == online && anna.sees("uwe") == online }
        anna.nothingFor("bob", "eve")
    }

    @Test
    fun offlineEinschaltenDannBlockierenSchicktKeinenSchluessel() = e2e { scope ->
        val (anna, bob, uwe, eve) = friends(scope, "anna", "bob", "uwe", "eve")
        for (one in listOf(bob, uwe, eve)) one.shareStatus()
        eventually("angeboten") { listOf(bob, uwe, eve).all { it.settled() } }
        anna.stop()
        anna.shareStatus()
        assertEquals(3, anna.store.outbox().size)
        anna.client.setBlocked("bob", true)
        anna.client.setHidden("uwe", true)
        assertEquals(listOf("eve"), anna.store.outbox().map { it.chat })
        assertNull(anna.store.statusKeys("bob")); assertNull(anna.store.statusKeys("uwe"))
        anna.start(scope)
        eventually("eve sieht sie") { eve.sees("anna") == online }
        pause()
        anna.nothingFor("bob", "uwe")
        assertTrue(bob.client.statuses.value.isEmpty() && uwe.client.statuses.value.isEmpty())
    }

    /** Am Client vorbei versteckt, damit allein die Prüfung direkt vor dem Senden zählt. */
    @Test
    fun verstecktWaehrendDesSendensGehtNichtMehrHinaus() = e2e { scope ->
        val (anna, bob, uwe) = friends(scope, "anna", "bob", "uwe")
        val gone = CopyOnWriteArrayList<String>()
        anna.api.beforeSend = { frame ->
            if (frame is ClientFrame.Send && frame.quiet && gone.isEmpty()) {
                val other = if (frame.to == "bob") "uwe" else "bob"
                gone += other
                // Die Absprache ist schon verschlüsselt und wartet nur noch.
                anna.store.transaction {
                    val item = anna.store.outbox().single { it.chat == other }
                    anna.store.putOutbox(OutboxItem(item.messageId, other, Ciphertext(2, byteArrayOf(1))))
                    anna.store.setHidden(other, true)
                }
            }
        }
        anna.shareStatus()
        eventually("leer") { gone.isNotEmpty() && anna.settled() }
        pause()
        anna.nothingFor(gone.single())
        assertTrue(anna.store.reactions("!status:${gone.single()}").isEmpty())
        assertEquals(1, anna.agreements(listOf("bob", "uwe").single { it != gone.single() }).size)
        assertTrue(listOf(bob, uwe).all { it.client.connection.value == ConnectionState.ONLINE })
    }

    @Test
    fun versteckenWaehrendEinZettelHinausgehtNimmtIhnZurueck() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(present = false); bob.shareStatus(present = false)
        eventually("abgesprochen") { anna.store.statusKeys("bob")?.theirs != null && bob.store.statusKeys("anna")?.theirs != null && anna.settled() }
        anna.api.beforeSend = { if (it is ClientFrame.Slip) anna.client.setHidden("bob", true) }
        anna.client.setPresent(true)
        eventually("zurückgenommen") { anna.api.sent.any { it is ClientFrame.DropSlip } }
        val order = anna.api.sent.filter { it is ClientFrame.Slip || it is ClientFrame.DropSlip }
        assertTrue(order.size == 2 && order[0] is ClientFrame.Slip && order[1] is ClientFrame.DropSlip)
        eventually("nichts wartet") { slips.accounts().isEmpty() }
        assertNull(anna.store.statusKeys("bob")?.own)
    }

    @Test
    fun versteckenZiehtWartendenZettelZurueck() = e2e { scope ->
        val (anna, bob, uwe) = friends(scope, "anna", "bob", "uwe")
        // Beide holen nichts ab, also warten die Zettel beim Server.
        for (one in listOf(bob, uwe)) one.shareStatus(present = false)
        anna.shareStatus()
        val (toBob, toUwe) = listOf("bob", "uwe").map { anna.store.contact(it)!!.accountId!! }
        eventually("Zettel warten") { slips.accounts().containsAll(listOf(toBob, toUwe)) }
        anna.client.setHidden("bob", true)
        eventually("zurückgezogen") { toBob !in slips.accounts() }
        assertTrue(toUwe in slips.accounts())
        // Ohne Verbindung wird es nachgeholt.
        anna.stop()
        anna.client.setHidden("uwe", true)
        pause(200)
        assertTrue(toUwe in slips.accounts())
        anna.start(scope)
        eventually("nachgeholt") { slips.accounts().isEmpty() }
        // Hat der Server danach etwas beantwortet, kam es an, und nichts erinnert mehr daran.
        eventually("vergessen") { anna.store.allStatusKeys().isEmpty() }
        bob.client.setPresent(true); uwe.client.setPresent(true)
        pause()
        assertTrue(bob.client.statuses.value.isEmpty() && uwe.client.statuses.value.isEmpty())
    }

    /** Das Netz ist weg, und das Handy schläft, bevor es jemand merkt. */
    @Test
    fun ruecknahmeAufToterLeitungGehtNachDemVerbindenNochEinmal() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        bob.shareStatus(present = false)
        anna.shareStatus()
        val toBob = anna.store.contact("bob")!!.accountId!!
        eventually("Zettel wartet") { toBob in slips.accounts() }
        eventually("Ruhe") { anna.settled() && bob.settled() }
        anna.api.lost = { true }
        anna.client.setHidden("bob", true)
        eventually("ins Leere") { anna.api.sent.any { it is ClientFrame.DropSlip } }
        pause(200)
        anna.pass(hour)
        pause()
        assertEquals(toBob, anna.store.statusKeys("bob")?.dropAccount)
        assertTrue(toBob in slips.accounts())
        anna.api.lost = { false }
        anna.client.networkChanged()
        eventually("nachgeholt") { slips.accounts().isEmpty() }
        eventually("vergessen") { anna.store.allStatusKeys().isEmpty() }
        bob.client.setPresent(true)
        pause()
        assertTrue(bob.client.statuses.value.isEmpty())
        assertEquals(ConnectionState.ONLINE, anna.client.connection.value)
    }

    /** Der Server hat die Rücknahme wegen zu vieler Anfragen nicht bearbeitet. Dann darf die App sie nicht vergessen. */
    @Test
    fun ruecknahmeUeberDerGrenzeGiltNichtAlsErledigt() = e2e(Limits(slipDropsPerMinute = 1)) { scope ->
        val (anna, bob, uwe) = friends(scope, "anna", "bob", "uwe")
        for (one in listOf(bob, uwe)) one.shareStatus(present = false)
        anna.shareStatus()
        val accounts = listOf("bob", "uwe").map { anna.store.contact(it)!!.accountId!! }
        eventually("Zettel warten") { slips.accounts().containsAll(accounts) }
        eventually("Ruhe") { listOf(anna, bob, uwe).all { it.settled() } }
        anna.client.setHidden("bob", true)
        eventually("die erste zählt") { accounts[0] !in slips.accounts() && anna.store.statusKeys("bob") == null }
        val logins = anna.api.logins
        anna.client.setHidden("uwe", true)
        eventually("getrennt und neu verbunden") { anna.api.logins > logins + 1 }
        assertTrue(accounts[1] in slips.accounts())
        assertEquals(accounts[1], anna.store.statusKeys("uwe")?.dropAccount)
        clock.advance(Duration.ofMinutes(1))
        anna.client.retryNow()
        eventually("nachgeholt") { slips.accounts().isEmpty() }
        eventually("vergessen") { anna.store.allStatusKeys().isEmpty() }
    }

    /** Fremder Status steht nur im Arbeitsspeicher und nie auf dem Handy. So bleibt es, siehe Hinweis in den Einstellungen. */
    @Test
    fun nachNeustartDerAppFehltDerStatusBisZumNaechstenZettel() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(OwnStatus.AWAY); bob.shareStatus()
        eventually("abwesend") { bob.sees("anna") == away && agreed(anna, bob) }
        // Sonst liegt ein zweiter Zettel von Anna noch beim Server und kommt erst nach dem Neustart an.
        eventually("Zettel verarbeitet") { anna.store.statusKeys("bob")?.own != null && settledNumbers(anna, bob) }
        bob.reopen()
        assertTrue(bob.client.statuses.value.isEmpty())
        bob.client.setOwnStatus(OwnStatus.AUTO)
        bob.client.setPresent(true)
        val before = anna.slips("bob").size
        bob.start(scope)
        eventually("wieder verbunden") { bob.client.connection.value == ConnectionState.ONLINE && ClientFrame.WantSlips in bob.api.sent }
        anna.pass(hour)
        pause()
        assertTrue(bob.client.statuses.value.isEmpty())
        assertEquals(before, anna.slips("bob").size, "Anna erfährt vom Neustart nichts")
        bob.client.sendText("anna", "geht weiter")
        eventually("Nachricht da") { "geht weiter" in anna.texts("bob") }
        anna.client.setOwnStatus(OwnStatus.QUIET)
        eventually("der nächste Zettel") { bob.sees("anna") == SeenStatus(StatusKind.QUIET, 0) }
        assertEquals(ConnectionState.ONLINE, bob.client.connection.value)
    }

    @Test
    fun ruecknahmeGehtAuchBeimAbholenHinaus() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        bob.shareStatus(present = false)
        anna.shareStatus()
        eventually("Zettel wartet") { anna.store.contact("bob")!!.accountId!! in slips.accounts() }
        eventually("Ruhe") { anna.settled() && bob.settled() }
        anna.stop()
        anna.client.setHidden("bob", true)
        anna.api.sent.clear()
        assertTrue(anna.client.fetchOnce(10.seconds, idleMillis = 400))
        assertTrue(slips.accounts().isEmpty())
        assertEquals(1, anna.api.sent.count { it is ClientFrame.DropSlip })
        assertTrue(anna.api.sent.none { it is ClientFrame.Slip || it == ClientFrame.WantSlips })
        assertTrue(anna.store.allStatusKeys().isEmpty(), "nichts erinnert mehr daran")
    }

    @Test
    fun blockierenSchicktKeineAbsage() = e2e { scope ->
        val (anna, bob, uwe) = friends(scope, "anna", "bob", "uwe")
        for (one in listOf(anna, bob, uwe)) one.shareStatus()
        bothOnline(anna, bob); bothOnline(anna, uwe)
        val before = anna.agreements("bob").size to anna.agreements("uwe").size
        anna.client.setBlocked("bob", true)
        anna.client.setHidden("uwe", true)
        pause()
        assertEquals(before, anna.agreements("bob").size to anna.agreements("uwe").size)
        // Auch das Ausschalten danach verrät ihnen nichts.
        anna.client.setStatusSharing(false)
        pause()
        assertEquals(before, anna.agreements("bob").size to anna.agreements("uwe").size)
        for (one in listOf(bob, uwe)) {
            assertEquals(online, one.sees("anna"))
            one.pass(5 * minute)
            eventually("läuft von selbst ab") { one.sees("anna") == justNow }
        }
        assertEquals(1, uwe.texts("anna").size)
    }

    @Test
    fun ohneEigeneNachrichtKeinSchluessel() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        eventually("Ruhe") { anna.settled() && bob.settled() }
        anna.shareStatus(); bob.shareStatus()
        pause()
        anna.nothingFor("bob"); bob.nothingFor("anna")
        anna.client.sendText("bob", "hallo")
        eventually("Anna bietet an") { bob.store.statusKeys("anna")?.theirs != null }
        pause()
        bob.nothingFor("anna")
        assertTrue(anna.slips("bob").isEmpty())
        assertTrue(anna.client.statuses.value.isEmpty() && bob.client.statuses.value.isEmpty())
        bob.client.sendText("anna", "auch hallo")
        bothOnline(anna, bob)
    }

    /** Bob schreibt, Anna reagiert nur. Auch Selbstlöschen und Gruppeneinladung sind kein Schreiben. */
    @Test
    fun reaktionSelbstloeschenUndEinladungReichenNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        bob.client.sendText("anna", "hallo")
        eventually("da") { anna.texts("bob").size == 1 }
        anna.client.react("bob", anna.store.messages("bob").single().id, "👍")
        anna.client.setTimer("bob", 60)
        anna.client.createGroup("Runde", listOf("bob"))
        eventually("Ruhe") { anna.settled() && bob.store.groups().isNotEmpty() }
        anna.shareStatus(); bob.shareStatus()
        pause()
        anna.nothingFor("bob")
        assertNull(anna.store.statusKeys("bob")?.own)
        anna.client.noteCall("bob", outgoing = false, EndReason.HANGUP, 5)
        anna.client.setStatusSharing(false); anna.client.setStatusSharing(true)
        pause()
        anna.nothingFor("bob")
        // Ein eigener Anruf genügt.
        anna.client.noteCall("bob", outgoing = true, EndReason.HANGUP, 5)
        anna.client.setStatusSharing(false); anna.client.setStatusSharing(true)
        bothOnline(anna, bob)
    }

    @Test
    fun abspracheMachtKeineAnfrage() = e2e { scope ->
        val bob = device("bob").start(scope)
        val eve = device("eve").start(scope)
        bob.shareStatus()
        val events = CopyOnWriteArrayList<Any>()
        val listening = listOf(
            scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { bob.client.requests.collect { events += it } },
            scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { bob.client.incoming.collect { events += it } },
        )
        // An der App vorbei, sonst ginge ihr Name voraus.
        fun forge(id: String, status: Content.StatusKey) {
            eve.store.transaction {
                eve.store.saveMessage(StoredMessage(id, "bob", true, Content.Reaction("", null, status = status), MessageState.WAITING, 1, true))
                eve.store.putOutbox(OutboxItem(id, "bob", null))
            }
            eve.client.networkChanged()
        }
        forge("s1", Content.StatusKey(ByteArray(32), ask = true))
        forge("s2", Content.StatusKey())
        eventually("beide gelesen") { bob.opened.count { "status" in it } == 2 && eve.settled() }
        pause()
        assertTrue(events.isEmpty())
        val contact = bob.store.contact("eve")!!
        assertFalse(contact.listed || contact.request)
        assertTrue(bob.store.messages("eve").isEmpty() && bob.store.reactions("eve").isEmpty())
        assertNull(bob.store.statusKeys("eve"))
        bob.nothingFor("eve")
        assertTrue(bob.client.statuses.value.isEmpty())
        listening.forEach { it.cancel() }
    }

    @Test
    fun abspracheUnterUngeklaertemSchluesselWirdVerworfenUndSpaeterNachgeholt() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        val old = bob.store.statusKeys("anna")!!.own!!
        val newAnna = replaced(anna, scope)
        newAnna.shareStatus()
        val opened = bob.opened.count { "\"status\"" in it }
        newAnna.client.sendText("bob", "ich bin es")
        eventually("Absprache gelesen") { bob.opened.count { "\"status\"" in it } > opened && bob.store.contact("anna")!!.pendingIdentityKey != null }
        eventually("Status weg") { bob.client.statuses.value.isEmpty() && bob.store.statusKeys("anna")?.own == null }
        pause()
        assertNull(bob.store.statusKeys("anna")?.theirs)
        assertTrue(newAnna.client.statuses.value.isEmpty())
        assertTrue(bob.client.confirmNewKey("anna"))
        bothOnline(newAnna, bob)
        assertFalse(bob.store.statusKeys("anna")!!.own.contentEquals(old))
    }

    @Test
    fun abspracheUnterFremdemSchluesselWirktNicht() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        val other = SecondHand(bob, bob.api.keyBundle("anna"))
        other.send("f1", Content.Text("ungeklärt"))
        eventually("Warnung") { anna.store.contact("bob")!!.pendingIdentityKey.contentEquals(other.key) }
        settled(anna, bob)
        bob.store.transaction { bob.store.deleteAllSessions("anna") }
        bob.client.sendText("anna", "echt")
        eventually("echt") { "echt" in anna.texts("bob") }
        assertTrue(anna.client.verifyScan("bob", bob.store.identityKeyPair.publicKey.serialize()))
        bothOnline(anna, bob)
        val before = anna.store.statusKeys("bob")!!
        val sent = anna.agreements("bob").size

        other.send("f2", Content.Reaction("", null, status = Content.StatusKey(ByteArray(32) { 7 }, ask = true)), bare = true)
        other.send("f3", Content.Reaction("", null, status = Content.StatusKey()), bare = true)
        bob.client.sendText("anna", "danach")
        eventually("danach") { "danach" in anna.texts("bob") }
        pause()
        val after = anna.store.statusKeys("bob")!!
        assertContentEquals(before.own, after.own)
        assertContentEquals(before.theirs, after.theirs)
        assertEquals(sent, anna.agreements("bob").size)
        assertEquals(online, anna.sees("bob"))
    }

    @Test
    fun abholenImHintergrundSendetUndVerbrauchtKeineZettel() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        bob.stop()
        // Bis der Server das Ende bemerkt, gäbe er den Zettel noch der alten Verbindung.
        pause()
        val account = anna.store.contact("bob")!!.accountId!!
        anna.client.setOwnStatus(OwnStatus.AWAY)
        eventually("Zettel wartet") { account in slips.accounts() }
        bob.api.sent.clear()
        bob.pass(4 * minute)
        assertTrue(bob.client.fetchOnce(10.seconds, idleMillis = 400))
        assertTrue(bob.api.sent.none { it is ClientFrame.Slip || it == ClientFrame.WantSlips })
        assertTrue(account in slips.accounts())
        bob.start(scope)
        eventually("erst mit offener App") { bob.sees("anna") == away }
        assertTrue(bob.slips("anna").isNotEmpty())
    }

    @Test
    fun onlineLaeuftNachFuenfMinutenAb() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        anna.stop()
        bob.pass(5 * minute - 1)
        pause()
        assertEquals(online, bob.sees("anna"))
        bob.pass(1)
        eventually("abgelaufen") { bob.sees("anna") == justNow }
        bob.pass(2 * hour)
        eventually("zwei Stunden") { bob.sees("anna") == SeenStatus(StatusKind.LAST_SEEN, 2) }
        // Auch ohne Verbindung und ohne den Takt stimmt es beim Öffnen.
        bob.stop()
        bob.pass(hour)
        bob.client.setPresent(true)
        assertEquals(SeenStatus(StatusKind.LAST_SEEN, 3), bob.sees("anna"))
    }

    @Test
    fun liegezeitZaehltMit() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(present = false); bob.shareStatus(present = false)
        eventually("abgesprochen") { listOf(anna to "bob", bob to "anna").all { (me, to) -> me.store.statusKeys(to)?.theirs != null && me.settled() } }
        anna.client.setPresent(true)
        eventually("wartet") { slips.accounts().isNotEmpty() }
        anna.stop()
        clock.advance(Duration.ofHours(3))
        bob.client.setPresent(true)
        eventually("schon drei Stunden her") { bob.sees("anna") == SeenStatus(StatusKind.LAST_SEEN, 3) }
    }

    @Test
    fun nach24StundenIstDerStatusWeg() = e2e { scope ->
        val (anna, bob, uwe) = friends(scope, "anna", "bob", "uwe")
        for (one in listOf(anna, bob, uwe)) one.shareStatus()
        anna.client.setOwnStatus(OwnStatus.AWAY)
        eventually("abgesprochen") { agreed(anna, bob) }
        eventually("abwesend") { bob.sees("anna") == away }
        pause()
        anna.stop()
        bob.pass(24 * hour - 1)
        pause()
        assertEquals(away, bob.sees("anna"))
        bob.pass(1)
        eventually("weg") { bob.client.statuses.value.isEmpty() }
    }

    @Test
    fun nichtStoerenTraegtDieRestdauer() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        bob.client.setStatusSharing(false)
        anna.client.setOwnStatus(OwnStatus.QUIET, 60)
        clock.advance(Duration.ofMinutes(20))
        eventually("Absage da") { anna.store.statusKeys("bob")!!.theirs == null }
        bob.client.setStatusSharing(true)
        eventually("nicht stören") { bob.sees("anna") == SeenStatus(StatusKind.QUIET, 0) }
        bob.pass(40 * minute - 1)
        pause()
        assertEquals(StatusKind.QUIET, bob.sees("anna")?.kind)
        bob.pass(1)
        eventually("vorbei") { bob.sees("anna") == null }
        // Danach geht von selbst nichts hinaus.
        val before = anna.slips("bob").size
        clock.advance(Duration.ofHours(30))
        anna.pass(30 * hour)
        pause()
        assertEquals(before, anna.slips("bob").size)
    }

    @Test
    fun wiederholterZettelZaehltNicht() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val seen = CopyOnWriteArrayList<ServerFrame.Slip>()
        var replay = false
        bob.api.onIncoming = { frame ->
            if (frame is ServerFrame.Slip) { seen += frame; if (replay) seen.first() else frame } else frame
        }
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        anna.client.setOwnStatus(OwnStatus.AWAY)
        eventually("abwesend") { bob.sees("anna") == away }
        replay = true
        val before = seen.size
        anna.client.setOwnStatus(OwnStatus.QUIET)
        eventually("alter Zettel noch einmal") { seen.size == before + 1 }
        pause()
        assertEquals(away, bob.sees("anna"))
        replay = false
        anna.client.setOwnStatus(OwnStatus.AUTO)
        eventually("ein neuer gilt") { bob.sees("anna") == online }
    }

    @Test
    fun nachDemUmschaltenGeltenAlteZettelNichtWieder() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val old = CopyOnWriteArrayList<ServerFrame.Slip>()
        var replay = false
        anna.api.onIncoming = { frame ->
            if (frame is ServerFrame.Slip) { if (replay) old.last() else frame.also { old += it } } else frame
        }
        anna.shareStatus(); bob.shareStatus(OwnStatus.AWAY)
        eventually("abwesend") { anna.sees("bob") == away }
        eventually("Ruhe") { anna.settled() && bob.settled() }
        val key = bob.store.statusKeys("anna")!!.own!!
        replay = true
        bob.client.setOwnStatus(OwnStatus.AUTO)
        anna.client.setStatusSharing(false)
        anna.client.setStatusSharing(true)
        eventually("abgesprochen") { anna.store.statusKeys("bob")?.theirs != null && anna.settled() && bob.settled() }
        bob.pass(4 * minute)
        pause()
        assertNull(anna.sees("bob"))
        assertFalse(bob.store.statusKeys("anna")!!.own.contentEquals(key))
        replay = false
        for (one in listOf(anna, bob)) one.pass(4 * minute)
        bothOnline(anna, bob)
    }

    @Test
    fun gleichzeitigesUmschaltenEndet() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        anna.stop(); bob.stop()
        for (one in listOf(anna, bob)) {
            one.api.sent.clear()
            one.client.setStatusSharing(false); one.client.setStatusSharing(true)
        }
        anna.start(scope); bob.start(scope)
        bothOnline(anna, bob)
        pause()
        assertContentEquals(anna.store.statusKeys("bob")!!.own, bob.store.statusKeys("anna")!!.theirs)
        assertContentEquals(bob.store.statusKeys("anna")!!.own, anna.store.statusKeys("bob")!!.theirs)
        assertTrue(anna.agreements("bob").size <= 2 && bob.agreements("anna").size <= 2, "je ein Angebot und eine Antwort")
    }

    @Test
    fun abwesendVerraetDasOeffnenNicht() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(OwnStatus.AWAY); bob.shareStatus()
        eventually("abwesend") { bob.sees("anna") == away }
        eventually("Ruhe") { agreed(anna, bob) }
        pause()
        // Antworten beide mit einem neuen Schlüssel, geht der Zettel schon beim Absprechen zweimal hinaus.
        val first = anna.slips("bob").size
        assertTrue(first in 1..2)
        suspend fun openAndClose() {
            anna.client.setPresent(true); pause(200)
            anna.pass(10 * minute); pause(200)
            anna.client.setPresent(false); pause(200)
        }
        openAndClose()
        // Auch nach einem Neustart der App, selbst wenn sie die Auswahl erst nach dem Verbinden nennt.
        anna.reopen()
        clock.advance(Duration.ofHours(19))
        anna.client.setPresent(true)
        anna.start(scope)
        pause()
        anna.client.setOwnStatus(OwnStatus.AWAY)
        openAndClose()
        assertEquals(first, anna.slips("bob").size)
        clock.advance(Duration.ofHours(1))
        eventually("einmal am Tag neu") { anna.slips("bob").size == first + 1 }
        pause()
        assertEquals(first + 1, anna.slips("bob").size)
        assertEquals(away, bob.sees("anna"))
    }

    @Test
    fun neuesHandyBekommtNeuenSchluessel() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        val old = bob.store.statusKeys("anna")!!
        val account = bob.store.contact("anna")!!.accountId!!
        val file = anna.backup()
        anna.stop()
        val phone = empty("anna").also { it.backups.restore(ByteArrayInputStream(file), testCode) }
        assertTrue(phone.client.restoreAccount())
        assertFalse(phone.store.statusSharing())
        assertTrue(phone.store.allStatusKeys().isEmpty())
        phone.start(scope)
        eventually("erkannt") { bob.store.statusKeys("anna")?.own?.contentEquals(old.own) == false }
        assertNull(bob.store.statusKeys("anna")!!.theirs)
        assertNull(bob.sees("anna"))
        eventually("zurückgenommen") { bob.drops().isNotEmpty() }
        assertEquals(setOf(account), bob.drops(), "der alte Zettel liegt unter der alten Kontonummer")
        val before = bob.slips("anna").size
        bob.pass(4 * minute)
        pause()
        assertEquals(before, bob.slips("anna").size)
        phone.shareStatus()
        bothOnline(phone, bob)
        assertContentEquals(bob.store.statusKeys("anna")!!.own, phone.store.statusKeys("bob")!!.theirs)
    }

    /** Gleicher Schlüssel, neues Handy, und hier gibt es nur noch abgelegte Sitzungen. Einmal mit, einmal ohne alte Kontonummer. */
    @Test
    fun neuesHandyWirdAuchOhneGeltendeSitzungErkannt() = e2e { scope ->
        val (anna, bob, uwe) = friends(scope, "anna", "bob", "uwe")
        for (one in listOf(anna, bob, uwe)) one.shareStatus()
        bothOnline(anna, bob); bothOnline(anna, uwe)
        anna.stop()
        val old = listOf("bob", "uwe").associateWith { anna.store.statusKeys(it)!!.own!! }
        val account = anna.store.contact("uwe")!!.accountId!!
        for (one in listOf(bob, uwe)) {
            val file = one.backup()
            one.stop()
            val phone = empty(one.name).also { it.backups.restore(ByteArrayInputStream(file), testCode) }
            assertTrue(phone.client.restoreAccount())
            val address = signalAddress(one.name)
            anna.store.storeSession(address, anna.store.loadSession(address).apply { archiveCurrentState() })
        }
        // So bleibt es nach der Antwort des Servers, dass das Konto umgezogen ist.
        anna.store.saveContact(anna.store.contact("bob")!!.copy(accountId = null))
        for (name in old.keys) anna.client.sendText(name, "noch da?")
        anna.start(scope)
        eventually("verschickt") { anna.settled() }
        for ((name, key) in old) {
            val now = anna.store.statusKeys(name)
            assertNull(now?.theirs, name)
            assertFalse(now?.own.contentEquals(key), name)
        }
        assertTrue(anna.client.statuses.value.isEmpty())
        // Bei Bob ist die alte Nummer schon vergessen.
        eventually("zurückgenommen") { anna.drops().isNotEmpty() }
        assertEquals(setOf(account), anna.drops())
    }

    /** Neues Handy beim Gegenüber, und der Eintrag zu seinem Status ist kaputt. Schreiben muss trotzdem gehen. */
    @Test
    fun unlesbarerStatusHaeltNachUmzugKeineNachrichtAuf() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        anna.stop()
        val file = bob.backup()
        bob.stop()
        val phone = empty("bob").also { it.backups.restore(ByteArrayInputStream(file), testCode) }
        assertTrue(phone.client.restoreAccount())
        val address = signalAddress("bob")
        anna.store.storeSession(address, anna.store.loadSession(address).apply { archiveCurrentState() })
        val account = anna.store.contact("bob")!!.accountId!!
        anna.unreadableStatus = "bob"
        anna.api.sent.clear()
        anna.client.sendText("bob", "noch da?")
        anna.start(scope)
        eventually("verschickt") { anna.sent("bob").last().state == MessageState.SENT }
        // Der letzte Zettel lag unter der alten Kontonummer.
        eventually("zurückgenommen") { account in anna.drops() }
    }

    /** Neuer Schlüssel beim Gegenüber und kaputter Status-Eintrag: Die Sperre greift trotzdem, alles andere geht weiter. */
    @Test
    fun unlesbarerStatusStoertDieSperreBeiNeuemSchluesselNicht() = e2e { scope ->
        val (anna, bob, uwe) = friends(scope, "anna", "bob", "uwe")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        bob.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob").start(scope)
        anna.unreadableStatus = "bob"
        anna.api.sent.clear()
        anna.client.sendText("bob", "eins")
        anna.client.sendText("uwe", "zwei")
        eventually("blockiert") { anna.sent("bob").last().state == MessageState.BLOCKED_KEY_CHANGE }
        eventually("uwe liest") { "zwei" in uwe.texts("anna") }
        anna.client.setOwnStatus(OwnStatus.AWAY)
        pause()
        anna.nothingFor("bob")
        assertTrue(newBob.client.statuses.value.isEmpty())
    }

    @Test
    fun unlesbarerStatusVerhindertDasBlockierenNicht() = e2e { scope ->
        val (anna, bob, uwe) = friends(scope, "anna", "bob", "uwe")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        anna.unreadableStatus = "bob"
        anna.client.setBlocked("bob", true)
        assertTrue(anna.store.contact("bob")!!.blocked)
        anna.assertDropped("bob")
        anna.api.sent.clear()
        anna.client.setOwnStatus(OwnStatus.AWAY)
        anna.client.sendText("uwe", "weiter")
        eventually("uwe liest") { "weiter" in uwe.texts("anna") }
        pause()
        anna.nothingFor("bob")
    }

    /** Anna sieht Bob und ist getrennt, ihr Eintrag zu seinem Status ist kaputt. */
    private suspend fun ServerTest.brokenEntry(scope: CoroutineScope): List<Device> {
        val all = friends(scope, "anna", "bob", "uwe")
        val (anna, bob, uwe) = all
        anna.shareStatus(); bob.shareStatus(); uwe.shareStatus()
        bothOnline(anna, bob)
        bothOnline(anna, uwe)
        anna.stop()
        anna.unreadableStatus = "bob"
        anna.api.sent.clear()
        return all
    }

    /** Kein Schlüssel mehr, weder der eigene noch seiner. */
    private fun Device.assertDropped(name: String) {
        val keys = store.statusKeys(name)
        assertTrue(keys == null || keys.own == null && keys.theirs == null, "Eintrag zu $name")
    }

    /** Wieder verbunden geht die Rücknahme hinaus, sonst nichts. */
    private suspend fun ServerTest.onlyTakenBack(scope: CoroutineScope, anna: Device, account: String) {
        anna.start(scope)
        eventually("zurückgenommen") { account in anna.drops() }
        pause()
        anna.nothingFor("bob")
    }

    private fun Device.account(name: String) = store.contact(name)!!.accountId!!

    @Test
    fun unlesbarerStatusVerhindertDasVersteckenNicht() = e2e { scope ->
        val (anna) = brokenEntry(scope)
        anna.client.setHidden("bob", true)
        assertTrue(anna.store.contact("bob")!!.hidden)
        anna.assertDropped("bob")
        onlyTakenBack(scope, anna, anna.account("bob"))
    }

    @Test
    fun unlesbarerStatusVerhindertDasLoeschenNicht() = e2e { scope ->
        val (anna) = brokenEntry(scope)
        anna.client.deleteChat("bob")
        assertTrue(anna.store.messages("bob").isEmpty())
        anna.assertDropped("bob")
        onlyTakenBack(scope, anna, anna.account("bob"))
    }

    @Test
    fun unlesbarerStatusVerhindertDasLoeschenDesVerstecktenNicht() = e2e { scope ->
        val (anna) = brokenEntry(scope)
        // Am Client vorbei, sonst wäre der Eintrag schon beim Verstecken weg.
        anna.store.setHidden("bob", true)
        anna.client.deleteHidden()
        val contact = anna.store.contact("bob")!!
        assertFalse(contact.hidden || contact.listed)
        assertTrue(anna.store.messages("bob").isEmpty())
        anna.assertDropped("bob")
        onlyTakenBack(scope, anna, anna.account("bob"))
    }

    @Test
    fun unlesbarerStatusVerhindertDasBestaetigenPerCodeNicht() = e2e { scope ->
        val (anna, bob) = brokenEntry(scope)
        val account = anna.account("bob")
        bob.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob")
        assertTrue(anna.client.verifyScan("bob", newBob.store.identityKeyPair.publicKey.serialize()))
        val contact = anna.store.contact("bob")!!
        assertTrue(contact.verified)
        assertNull(contact.pendingIdentityKey)
        anna.assertDropped("bob")
        // Der Zettel lag noch unter der alten Kontonummer.
        anna.start(scope)
        eventually("zurückgenommen") { account in anna.drops() }
    }

    @Test
    fun unlesbarerStatusVerhindertDasAusschaltenNicht() = e2e { scope ->
        val (anna, bob, uwe) = brokenEntry(scope)
        anna.client.setStatusSharing(false)
        assertFalse(anna.store.statusSharing())
        anna.assertDropped("bob")
        anna.assertDropped("uwe")
        anna.start(scope)
        eventually("zurückgenommen") { anna.account("bob") in anna.drops() }
        eventually("beide wissen es") { listOf(bob, uwe).all { it.store.statusKeys("anna")?.theirs == null } }
        // An Bob geht nur die Absage.
        assertEquals(1, anna.agreements("bob").size)
        assertEquals(0, anna.slips("bob").size)
    }

    /** Erst nach dem Abgleich kaputt: Beim Senden trifft es die schon wartende Absprache. */
    @Test
    fun unlesbarerStatusHaeltDasSendenNichtAuf() = e2e { scope ->
        val (anna, bob, uwe) = friends(scope, "anna", "bob", "uwe")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        for (on in listOf(false, true)) {
            anna.stop()
            anna.client.sendText("uwe", "vorweg $on")
            anna.client.setStatusSharing(on)
            anna.client.sendText("bob", "danach $on")
            anna.api.beforeSend = { if (it is ClientFrame.Send && it.to == "uwe") { anna.unreadableStatus = "bob"; anna.api.beforeSend = {} } }
            anna.start(scope)
            eventually("angekommen $on") { "vorweg $on" in uwe.texts("anna") && "danach $on" in bob.texts("anna") }
            eventually("Postausgang leer") { anna.store.outbox().isEmpty() }
        }
    }

    @Test
    fun unlesbarerVermerkUeberGesendetesStoertNichts() = e2e { scope ->
        val (anna) = brokenEntry(scope)
        anna.unreadableStatus = null
        anna.unreadableSent = true
        anna.client.setHidden("bob", true)
        assertTrue(anna.store.contact("bob")!!.hidden)
        onlyTakenBack(scope, anna, anna.account("bob"))
    }

    @Test
    fun angenommeneAnfrageFuehrtZurAbsprache() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.shareStatus(); bob.shareStatus()
        bob.client.addContact("anna")
        bob.client.sendText("anna", "darf ich?")
        eventually("Anfrage") { anna.store.contact("bob")?.request == true && "darf ich?" in anna.texts("bob") }
        eventually("Angebot verworfen") { anna.opened.any { "\"status\"" in it } && bob.settled() }
        pause()
        anna.nothingFor("bob")
        assertNull(anna.store.statusKeys("bob"))
        anna.client.acceptRequest("bob")
        pause()
        // Angenommen, aber noch nichts geschrieben.
        anna.nothingFor("bob")
        anna.client.sendText("bob", "klar")
        bothOnline(anna, bob)
    }

    /** Uwe ist Kontakt, bekommt aber nichts, weil Anna ihm nie geschrieben hat. Nach ihm darf nicht jede Nachricht neu fragen. */
    @Test
    fun gewoehnlicheNachrichtenPruefenNichtAlleKontakte() = e2e { scope ->
        val (anna, bob, uwe) = people(scope, "anna", "bob", "uwe")
        anna.client.sendText("bob", "hallo"); bob.client.sendText("anna", "hallo")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        pause()
        val before = anna.contactedAsked.get()
        for (n in 1..5) {
            anna.client.sendText("bob", "hin $n"); bob.client.sendText("anna", "her $n"); uwe.client.sendText("anna", "von uwe $n")
        }
        eventually("alles da") { bob.texts("anna").size == 6 && anna.texts("bob").size == 6 && anna.texts("uwe").size == 5 && anna.settled() }
        pause()
        assertEquals(before, anna.contactedAsked.get())
        anna.nothingFor("uwe")
        anna.client.sendText("uwe", "jetzt schon")
        eventually("angeboten") { anna.agreements("uwe").size == 1 }
    }

    /** Uwe durfte den Status aus wechselnden Gründen nicht bekommen. Fällt der Grund weg, folgt das Angebot ohne neue Verbindung. */
    @Test
    fun jedeAenderungDieDenStatusErlaubtFuehrtZumAngebot() = e2e { scope ->
        val (anna, uwe) = friends(scope, "anna", "uwe")
        anna.shareStatus()
        eventually("angeboten") { anna.agreements("uwe").size == 1 && anna.settled() }
        val logins = anna.api.logins
        val clean = anna.store.contact("uwe")!!
        val changes = listOf<Triple<String, Contact, suspend () -> Unit>>(
            Triple("angenommen", clean.copy(request = true)) { anna.client.acceptRequest("uwe") },
            Triple("Anfrage hinzugefügt", clean.copy(request = true)) { anna.client.addContact("uwe") },
            Triple("neuer Kontakt", clean.copy(listed = false)) { anna.client.addContact("uwe") },
            Triple("angeschrieben", clean.copy(listed = false)) { anna.client.sendText("uwe", "du") },
            Triple("wieder sichtbar", clean.copy(hidden = true)) { anna.client.setHidden("uwe", false) },
            Triple("Blockierung aufgehoben", clean.copy(blocked = true)) { anna.client.setBlocked("uwe", false) },
            Triple("alter Schlüssel gilt weiter", clean.copy(pendingIdentityKey = byteArrayOf(5, 1))) { anna.client.confirmNewKey("uwe") },
            Triple("angerufen", clean) {
                anna.store.deleteMessages("uwe")
                anna.client.noteCall("uwe", outgoing = true, reason = EndReason.HANGUP, seconds = null)
            },
        )
        for ((what, before, change) in changes) {
            // Am Client vorbei, damit allein die Änderung danach zählt.
            anna.store.transaction { anna.store.saveContact(before); anna.store.deleteStatusKeys("uwe") }
            val offers = anna.agreements("uwe").size
            pause(200)
            assertEquals(offers, anna.agreements("uwe").size, "zu früh: $what")
            change()
            eventually(what) { anna.agreements("uwe").size == offers + 1 && anna.settled() }
        }
        assertEquals(logins, anna.api.logins)
    }

    /** Falls doch einmal ein Anlass fehlt: Jede neue Verbindung sieht alle Kontakte durch. */
    @Test
    fun neueVerbindungFindetVergesseneKontakte() = e2e { scope ->
        val (anna) = friends(scope, "anna", "bob")
        anna.shareStatus()
        eventually("angeboten") { anna.agreements("bob").size == 1 && anna.settled() }
        anna.store.deleteStatusKeys("bob")
        pause()
        assertEquals(1, anna.agreements("bob").size)
        anna.client.networkChanged()
        eventually("noch einmal angeboten") { anna.agreements("bob").size == 2 }
    }

    @Test
    fun gescannterNeuerSchluesselBeendetDenStatusAuchOhneBestaetigung() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        bob.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val key = device("bob").store.identityKeyPair.publicKey.serialize()
        var asked = 0
        anna.api.onBundle = { if (++asked == 2) throw IOException("weg") else it }
        assertFailsWith<IOException> { anna.client.verifyScan("bob", key) }
        assertContentEquals(key, anna.store.contact("bob")!!.pendingIdentityKey)
        assertNull(anna.store.statusKeys("bob")?.own)
        assertNull(anna.store.statusKeys("bob")?.theirs)
        assertTrue(anna.client.statuses.value.isEmpty())
        eventually("zurückgenommen") { anna.api.sent.any { it is ClientFrame.DropSlip } }
    }

    @Test
    fun nachgefragterNeuerSchluesselBeendetDenStatusSofort() = e2e { scope ->
        val (anna, bob, uwe, eve) = people(scope, "anna", "bob", "uwe", "eve")
        for (one in listOf(uwe, eve)) { bob.client.addContact(one.name); one.client.addContact("bob") }
        bob.client.sendText("uwe", "hallo"); uwe.client.sendText("bob", "hallo")
        val chat = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Ruhe") { bob.group(chat) != null && uwe.group(chat) != null && uwe.texts("bob").size == 1 && listOf(anna, bob, uwe).all { it.settled() } }
        bob.shareStatus(); uwe.shareStatus()
        bothOnline(bob, uwe)
        // Der Verwalter nennt einen dritten Schlüssel, also passt auch der erfragte nicht, und an Uwe geht gar nichts.
        bob.stop(); uwe.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("uwe")
        val key = device("uwe").store.identityKeyPair.publicKey.serialize()
        bob.store.saveGroup(bob.group(chat)!!.let { it.copy(keys = it.keys + ("uwe" to fingerprint(byteArrayOf(3)))) })
        bob.client.sendText(chat, "an alle")
        bob.client.sendText("eve", "danach")
        assertNull(bob.store.contact("uwe")!!.pendingIdentityKey)
        assertNotNull(bob.store.statusKeys("uwe")?.own)
        // Gleich beim nächsten Frame, nicht erst beim nächsten Durchgang.
        val then = CopyOnWriteArrayList<Boolean>()
        bob.api.beforeSend = { if (it is ClientFrame.Send && it.to == "eve") then += bob.store.statusKeys("uwe")?.own == null }
        bob.start(scope)
        eventually("an eve") { then.isNotEmpty() }
        assertContentEquals(key, bob.store.contact("uwe")!!.pendingIdentityKey)
        assertTrue(then.first())
    }

    @Test
    fun geloeschterChatOhneNachrichtBekommtNichtsMehr() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        val before = anna.agreements("bob").size
        anna.client.deleteChat("bob")
        assertTrue(anna.client.statuses.value.isEmpty())
        assertNull(anna.store.statusKeys("bob")?.own)
        val slips = anna.slips("bob").size
        anna.pass(hour)
        pause()
        assertEquals(before to slips, anna.agreements("bob").size to anna.slips("bob").size)
        anna.client.sendText("bob", "doch noch")
        bothOnline(anna, bob)
    }

    @Test
    fun einzigeNachrichtGeloeschtNimmtDenStatusZurueck() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        anna.client.delete(anna.sent("bob").single())
        assertNull(anna.store.statusKeys("bob")?.own)
    }

    @Test
    fun geheimcodeVergessenLoeschtAuchDenStatus() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        anna.store.saveHiddenCode("apfel77")
        // Am Client vorbei: Trotzdem bleibt nach dem Löschen nichts.
        anna.store.setHidden("bob", true)
        anna.client.deleteHidden()
        assertTrue(anna.client.statuses.value.isEmpty())
        assertNull(anna.store.statusKeys("bob")?.own)
        assertNull(anna.store.statusKeys("bob")?.theirs)
    }

    @Test
    fun aufgehobeneBlockierungMachtKeinenKontakt() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val eve = device("eve").start(scope)
        bob.client.addContact("eve"); eve.client.addContact("bob")
        val chat = bob.client.createGroup("Runde", listOf("anna", "eve"))
        eventually("Gruppe") { anna.store.contact("eve") != null }
        assertFalse(anna.store.contact("eve")!!.listed)
        anna.client.setBlocked("eve", true)
        anna.client.setBlocked("eve", false)
        assertFalse(anna.store.contact("eve")!!.listed || anna.store.contact("eve")!!.blocked)
        // Auch wer hier noch gar nicht vorkommt.
        device("uwe")
        anna.client.setBlocked("uwe", true)
        assertTrue(anna.store.contact("uwe")!!.blocked)
        anna.client.setBlocked("uwe", false)
        assertFalse(anna.store.contact("uwe")!!.listed)
        anna.client.setBlocked("bob", true)
        anna.client.setBlocked("bob", false)
        assertTrue(anna.store.contact("bob")!!.listed)
        assertNotNull(anna.group(chat))
    }

    @Test
    fun aufgehobeneBlockierungBekommtNeuenSchluessel() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        val old = anna.store.statusKeys("bob")!!.own!!
        anna.client.setBlocked("bob", true)
        pause(200)
        anna.client.setBlocked("bob", false)
        eventually("neuer Schlüssel") { bob.store.statusKeys("anna")?.theirs?.contentEquals(old) == false }
        bothOnline(anna, bob)
        assertFalse(anna.store.statusKeys("bob")!!.own.contentEquals(old))
    }

    @Test
    fun alterServerOhneZettelBleibtVerbunden() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.stop()
        anna.api.onIncoming = { if (it is ServerFrame.Drained) ServerFrame.Drained(it.pushRegistered) else it }
        anna.start(scope)
        eventually("online") { anna.client.connection.value == ConnectionState.ONLINE }
        anna.shareStatus(); bob.shareStatus()
        eventually("abgesprochen") { anna.store.statusKeys("bob")?.theirs != null && anna.settled() }
        anna.client.setOwnStatus(OwnStatus.AWAY)
        anna.client.setHidden("bob", true)
        pause()
        assertTrue(anna.api.sent.none { it is ClientFrame.Slip || it is ClientFrame.DropSlip || it == ClientFrame.WantSlips })
        assertEquals(ConnectionState.ONLINE, anna.client.connection.value)
        anna.client.sendText("bob", "geht noch")
        eventually("Nachricht da") { "geht noch" in bob.texts("anna") }
    }

    @Test
    fun statusFehlerHaeltNachrichtenNichtAuf() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.shareStatus(); bob.shareStatus()
        bothOnline(anna, bob)
        anna.api.beforeSend = { if (it is ClientFrame.Slip || it is ClientFrame.DropSlip) error("kaputt") }
        bob.api.onIncoming = { if (it is ServerFrame.Slip) ServerFrame.Slip(it.from, it.fromAccountId, byteArrayOf(1, 2)) else it }
        anna.client.setOwnStatus(OwnStatus.AWAY)
        bob.client.setOwnStatus(OwnStatus.AWAY)
        for (n in 1..3) anna.client.sendText("bob", "n$n")
        bob.client.sendText("anna", "zurück")
        eventually("alles da") { "n3" in bob.texts("anna") && "zurück" in anna.texts("bob") }
        anna.api.beforeSend = {}
        eventually("nachgeholt") { anna.slips("bob").size >= 2 }
        assertEquals(ConnectionState.ONLINE, anna.client.connection.value)
    }

    @Test
    fun statusWecktNicht() {
        val tokens = CopyOnWriteArrayList<String>()
        val sender = object : PushSender {
            override suspend fun wake(token: String): PushResult { tokens += token; return PushResult.OK }
        }
        serverTest(push = sender, timings = PushTimings(intervalMillis = 200, ackGraceMillis = 300, retryMillis = 100)) {
            coroutineScope {
                val (anna, bob) = friends(this, "anna", "bob")
                bob.client.setPushToken("tok-bob")
                bob.shareStatus()
                eventually("angeboten") { bob.settled() }
                bob.stop()
                pause(600)
                tokens.clear()
                anna.shareStatus()
                eventually("Absprache wartet") { anna.settled() && count("envelopes") == 1 }
                anna.client.setStatusSharing(false)
                eventually("Absage wartet") { anna.settled() && count("envelopes") == 2 }
                pause(900)
                assertTrue(tokens.isEmpty())
                anna.client.sendText("bob", "wach auf")
                eventually("geweckt") { tokens.isNotEmpty() }
                anna.stop()
            }
        }
    }
}
