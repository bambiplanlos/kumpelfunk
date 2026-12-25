package de.kumpelfunk.server

import de.kumpelfunk.core.client.KeyStanding
import de.kumpelfunk.core.client.KeyWarning
import de.kumpelfunk.core.client.fingerprint
import de.kumpelfunk.core.client.keyStanding
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupPeer
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.ServerFrame
import java.io.ByteArrayInputStream
import kotlin.test.assertEquals
import java.io.IOException
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import org.junit.jupiter.api.Test

/** Der Server schiebt Schlüssel unter, und die Gruppe merkt es. */
class GroupKeysEndToEndTest {
    @Test
    fun sicherungBehaeltGruppenschluessel() = e2e {
        val anna = device("anna")
        val keys = mapOf("anna" to fingerprint(byteArrayOf(1)), "bob" to fingerprint(byteArrayOf(2)))
        val group = Group("g", "Runde", listOf("anna", "bob"), "bob", 4, keys = keys)
        anna.store.saveGroup(group)
        anna.store.saveGroupPeer(GroupPeer("g", "bob", keys, "gesagt", 5, "weg"))
        // Ohne Angaben sieht die Datei aus wie bis 1.14.
        anna.store.saveGroup(group.copy(id = "h", keys = emptyMap()))
        val phone = empty("anna")
        phone.backups.restore(ByteArrayInputStream(anna.backup()), testCode)
        assertEquals(group, phone.store.group("g"))
        assertEquals(GroupPeer("g", "bob", keys, dismissed = "weg"), phone.store.groupPeer("g", "bob"))
        assertEquals(group.copy(id = "h", keys = emptyMap()), phone.store.group("h"))
    }

    private val Device.key get() = store.identityKeyPair.publicKey.serialize()
    private val Device.mark get() = fingerprint(key)
    private fun Device.keys(chat: String) = group(chat)?.let { g -> g.keys.filterKeys { it in g.members } }.orEmpty()
    private fun Device.stateFor(chat: String, id: String, member: String) =
        store.deliveries(chat, id).single { it.member == member }.state

    /** Der Server gibt das Konto unter demselben Namen an ein fremdes Handy mit anderem Schlüssel. */
    private suspend fun ServerTest.impostor(real: Device, scope: CoroutineScope, vararg contacts: String): Device {
        real.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke(real.name)
        val fake = device(real.name).start(scope)
        for (name in contacts) fake.client.addContact(name)
        return fake
    }

    /** Anna verwaltet, bob und uwe kennen sich nur aus der Gruppe. */
    private suspend fun ServerTest.trio(scope: CoroutineScope): Pair<List<Device>, String> {
        val all = people(scope, "anna", "bob", "uwe")
        val chat = all[0].client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe da") { all.all { it.group(chat) != null } }
        return all to chat
    }

    /** Danach kennt jeder von beiden den echten Schlüssel des anderen. */
    private suspend fun talk(chat: String, a: Device, b: Device) {
        val first = a.client.sendText(chat, "Moin")
        val second = b.client.sendText(chat, "Moin Moin")
        eventually("alle zugestellt") {
            a.store.outgoing(first)!!.state == MessageState.DELIVERED && b.store.outgoing(second)!!.state == MessageState.DELIVERED
        }
    }

    // --- Der Verwalter bürgt ---

    @Test
    fun verwalterNenntSchluesselAllerMitglieder() = e2e { scope ->
        val (all, chat) = trio(scope)
        val marks = all.associate { it.name to it.mark }
        eventually("Schlüssel bei allen") { all.all { it.keys(chat) == marks } }
        assertEquals(1, all[1].group(chat)!!.revision)
    }

    @Test
    fun updateVerschicktEinmalAngaben() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob) = all
        anna.stop()
        for (device in all) device.store.saveGroup(device.group(chat)!!.copy(keys = emptyMap()))
        val before = bob.store.messages(chat).size
        anna.start(scope)
        eventually("Angaben da") { bob.keys(chat).size == 3 }
        assertEquals(2, bob.group(chat)!!.revision)
        assertEquals(before, bob.store.messages(chat).size)
        anna.stop()
        anna.start(scope)
        talk(chat, anna, bob)
        assertEquals(2, anna.group(chat)!!.revision)
    }

    @Test
    fun trotzdemSendenAendertAngabeNicht() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val fake = impostor(uwe, scope)
        anna.client.sendText("uwe", "Hallo?")
        eventually("neuer Schlüssel") { anna.store.contact("uwe")!!.pendingIdentityKey != null }
        assertTrue(anna.client.confirmNewKey("uwe"))
        anna.client.renameGroup(chat.substring(1), "Neu")
        eventually("umbenannt") { bob.group(chat)!!.name == "Neu" }
        assertEquals(uwe.mark, bob.keys(chat)["uwe"])
        // Erst der QR-Code überzeugt.
        assertTrue(anna.client.verify("uwe", fake.key))
        eventually("neue Angabe") { bob.keys(chat)["uwe"] == fake.mark }
    }

    @Test
    fun fehlendeAngabeLoeschtNichts() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob) = all
        val before = all.associate { it.name to it.mark }
        anna.forge("bob", chat.substring(1), "f1", Content.GroupState("Ohne", listOf("anna", "bob", "uwe"), "anna", 5))
        anna.client.sendText("bob", "weiter")
        eventually("neuer Stand") { bob.group(chat)!!.revision == 5 }
        assertEquals(before, bob.keys(chat))
    }

    @Test
    fun neuerVerwalterUebernimmtAngaben() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        talk(chat, bob, uwe)
        impostor(uwe, scope)
        bob.client.sendText("uwe", "Hallo?")
        eventually("neuer Schlüssel") { bob.store.contact("uwe")!!.pendingIdentityKey != null }
        assertTrue(bob.client.confirmNewKey("uwe"))
        anna.client.leaveGroup(chat.substring(1))
        eventually("bob verwaltet") { bob.group(chat)!!.admin == "bob" }
        bob.client.renameGroup(chat.substring(1), "Meine")
        assertEquals(mapOf("bob" to bob.mark, "uwe" to uwe.mark), bob.keys(chat))
    }

    // --- Anhalten ---

    @Test
    fun untergeschobenerSchluesselHaeltNurDiesesMitgliedAuf() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val eve = device("eve").start(scope)
        val stolen = bob.api.keyBundle("eve")
        bob.api.onBundle = {
            if (it.identityKey.contentEquals(uwe.key)) KeyBundle(
                it.accountId, stolen.identityKey, stolen.registrationId, stolen.signedPreKey, stolen.kyberPreKey, null,
            ) else it
        }
        val id = bob.client.sendText(chat, "geheim")
        eventually("anna liest") { anna.groupTexts(chat) == listOf("bob" to "geheim") }
        eventually("uwe angehalten") { bob.stateFor(chat, id, "uwe") == MessageState.BLOCKED_GROUP_KEY }
        eventually("anna quittiert") { bob.stateFor(chat, id, "anna") == MessageState.DELIVERED }
        assertNull(bob.store.outbox().single().ciphertext)
        assertTrue(eve.store.contacts().isEmpty())
        assertTrue(uwe.groupTexts(chat).isEmpty())
    }

    @Test
    fun einzelchatUndAndereGruppeLaufenWeiter() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (_, bob, uwe) = all
        val fake = impostor(uwe, scope)
        val held = bob.client.sendText(chat, "wartet")
        eventually("angehalten") { bob.stateFor(chat, held, "uwe") == MessageState.BLOCKED_GROUP_KEY }
        bob.client.addContact("uwe")
        for (n in 1..3) bob.client.sendText("uwe", "einzeln $n")
        eventually("Einzelchat") { fake.texts("bob") == listOf<String?>("einzeln 1", "einzeln 2", "einzeln 3") }
        val second = bob.client.createGroup("Zweite", listOf("uwe"))
        val id = bob.client.sendText(second, "geht")
        eventually("andere Gruppe") { bob.stateFor(second, id, "uwe") == MessageState.DELIVERED }
        assertEquals(MessageState.BLOCKED_GROUP_KEY, bob.stateFor(chat, held, "uwe"))
    }

    /** Früher reichte ein Tipp auf „Trotzdem senden“, und der Server las mit. */
    @Test
    fun vorgetaeuschtesNeuesHandyMitTrotzdemSenden() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (_, bob, uwe) = all
        talk(chat, bob, uwe)
        val fake = impostor(uwe, scope)
        val id = bob.client.sendText(chat, "geheim")
        eventually("angehalten") { bob.stateFor(chat, id, "uwe") == MessageState.BLOCKED_GROUP_KEY }
        assertNotNull(bob.store.contact("uwe")!!.pendingIdentityKey)
        assertTrue(bob.client.confirmNewKey("uwe"))
        bob.client.sendText("uwe", "danach")
        eventually("Einzelchat geht") { fake.texts("bob") == listOf<String?>("danach") }
        assertEquals(MessageState.BLOCKED_GROUP_KEY, bob.stateFor(chat, id, "uwe"))

        // Der QR-Code löst es, in der richtigen Reihenfolge.
        val later = bob.client.sendText(chat, "später")
        assertTrue(bob.client.verifyScan("uwe", fake.key))
        eventually("beide zugestellt") { listOf(id, later).all { bob.stateFor(chat, it, "uwe") == MessageState.DELIVERED } }
        assertEquals(listOf("geheim", "später"), fake.store.messages("?" + chat.substring(1)).map { (it.content as Content.Text).text })
    }

    @Test
    fun passendeAngabeLoestDenHalt() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val fake = impostor(uwe, scope)
        val id = bob.client.sendText(chat, "wartet")
        eventually("angehalten") { bob.stateFor(chat, id, "uwe") == MessageState.BLOCKED_GROUP_KEY }
        assertTrue(anna.client.verifyScan("uwe", fake.key))
        eventually("zugestellt") { bob.stateFor(chat, id, "uwe") == MessageState.DELIVERED }
    }

    @Test
    fun haltFragtDenSchluesselNurStuendlichAb() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (_, bob, uwe) = all
        val fake = impostor(uwe, scope)
        var asked = 0
        bob.api.onBundle = { if (it.identityKey.contentEquals(fake.key)) asked++; it }
        for (n in 1..5) bob.client.sendText(chat, "n$n")
        eventually("angehalten") { bob.store.outbox().size == 5 && bob.store.outbox().all { bob.store.delivery(it.messageId)!!.state == MessageState.BLOCKED_GROUP_KEY } }
        assertEquals(1, asked)
        clock.now = clock.now.plusSeconds(3_700)
        bob.client.sendText(chat, "n6")
        eventually("noch einmal gefragt") { asked == 2 }
    }

    @Test
    fun umzugMitSicherungLoestKeinenAlarmAus() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        talk(chat, bob, uwe)
        val file = uwe.backup()
        uwe.stop()
        val phone = empty("uwe")
        phone.backups.restore(ByteArrayInputStream(file), testCode)
        assertTrue(phone.client.restoreAccount())
        phone.start(scope)
        val id = bob.client.sendText(chat, "noch da?")
        eventually("neues Handy liest") { "bob" to "noch da?" in phone.groupTexts(chat) }
        phone.client.sendText(chat, "ja")
        eventually("alle lesen") { listOf(anna, bob).all { "uwe" to "ja" in it.groupTexts(chat) } }
        eventually("zugestellt") { bob.stateFor(chat, id, "uwe") == MessageState.DELIVERED }
        for (device in listOf(anna, bob, phone)) assertTrue(device.client.groupWarnings(chat.substring(1)).isEmpty())
    }

    // --- Zurückhalten ---

    @Test
    fun nachrichtUnterFalschemSchluesselBleibtUnsichtbar() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val id = chat.substring(1)
        talk(chat, bob, uwe)
        val fake = impostor(uwe, scope, "bob")
        fake.forge("bob", id, "f1", Content.Text("falsch"))
        fake.client.sendText("bob", "danach")
        eventually("angekommen") { "danach" in bob.texts("uwe") }
        assertFalse(bob.groupTexts(chat).any { it.second == "falsch" })
        assertTrue(bob.client.confirmNewKey("uwe"))
        // Auch eine neue Liste des Verwalters gibt nichts vorzeitig frei.
        anna.client.renameGroup(id, "Neu")
        eventually("umbenannt") { bob.group(chat)!!.name == "Neu" }
        assertFalse(bob.groupTexts(chat).any { it.second == "falsch" })

        // Nur was unter dem geklärten Schlüssel kam, erscheint.
        val hidden = bob.store.messages("?vouch:$id:uwe").single()
        bob.store.saveMessage(hidden.copy(id = "alt", sender = "3 anderer Schlüssel", content = Content.InGroup(id, "alt", Content.Text("fremd"))))
        assertTrue(bob.client.verify("uwe", fake.key))
        assertEquals(1, bob.groupTexts(chat).count { it == "uwe" to "falsch" })
        assertFalse(bob.groupTexts(chat).any { it.second == "fremd" })
        assertTrue(bob.store.messages("?vouch:$id:uwe").isEmpty())
    }

    @Test
    fun austrittUnterFalschemSchluesselEntferntNiemanden() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val fake = impostor(uwe, scope, "anna")
        fake.forge("anna", chat.substring(1), "f1", Content.GroupLeave)
        fake.client.sendText("anna", "danach")
        eventually("angekommen") { "danach" in anna.texts("uwe") }
        assertTrue(anna.client.confirmNewKey("uwe"))
        val id = anna.client.sendText(chat, "alle noch da?")
        eventually("bob liest") { anna.stateFor(chat, id, "bob") == MessageState.DELIVERED }
        assertEquals(listOf("anna", "bob", "uwe"), anna.group(chat)!!.members)
        assertEquals(listOf("anna", "bob", "uwe"), bob.group(chat)!!.members)
    }

    @Test
    fun ablageHatEineGrenzeUndMeldetSie() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val id = chat.substring(1)
        val fake = impostor(uwe, scope, "bob")
        for (n in 1..99) fake.forge("bob", id, "f$n", Content.Text("falsch $n"))
        fake.client.sendText("bob", "weiter")
        eventually("99 warten", 40) { bob.store.messages("?vouch:$id:uwe").size == 99 }
        assertFalse(bob.client.heldIsFull(id, "uwe"))
        for (n in 100..101) fake.forge("bob", id, "f$n", Content.Text("falsch $n"))
        fake.client.sendText("bob", "danach")
        eventually("angekommen") { "danach" in bob.texts("uwe") }
        assertEquals(100, bob.store.messages("?vouch:$id:uwe").size)
        assertTrue(bob.client.heldIsFull(id, "uwe"))
        anna.client.sendText(chat, "ich bin echt")
        eventually("anna geht weiter") { bob.groupTexts(chat) == listOf("anna" to "ich bin echt") }
        // Wird das Mitglied entfernt, verschwindet auch die Ablage.
        anna.client.removeMember(id, "uwe")
        eventually("entfernt") { bob.group(chat)!!.members == listOf("anna", "bob") }
        assertTrue(bob.store.messages("?vouch:$id:uwe").isEmpty())
    }

    @Test
    fun falscherVerwalterAendertNichtsAuchNichtMitTrotzdemSenden() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, _) = all
        val id = chat.substring(1)
        val fake = impostor(anna, scope, "bob")
        fake.forge("bob", id, "f1", Content.GroupState("Gekapert", listOf("anna", "bob"), "anna", 50, keys = mapOf("anna" to fake.mark)))
        fake.client.sendText("bob", "danach")
        eventually("angekommen") { "danach" in bob.texts("anna") }
        assertTrue(bob.client.confirmNewKey("anna"))
        assertEquals("Runde", bob.group(chat)!!.name)
        assertEquals(anna.mark, bob.keys(chat)["anna"])
        assertTrue(bob.client.verify("anna", fake.key))
        assertEquals("Gekapert", bob.group(chat)!!.name)
    }

    /** Gruppenname und Mitgliederliste sind auch privat. */
    @Test
    fun falschesHandyErfaehrtNichtsUeberDieGruppe() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val fake = impostor(uwe, scope)
        fake.client.addContact("anna")
        anna.client.sendText("uwe", "Hallo?")
        eventually("neuer Schlüssel") { anna.store.contact("uwe")!!.pendingIdentityKey != null }
        assertTrue(anna.client.confirmNewKey("uwe"))
        anna.client.renameGroup(chat.substring(1), "Geheim")
        eventually("umbenannt") { bob.group(chat)!!.name == "Geheim" }
        anna.client.sendText("uwe", "danach")
        eventually("Einzelchat") { "danach" in fake.texts("anna") }
        assertNull(fake.group(chat))
        assertTrue(anna.client.verify("uwe", fake.key))
        eventually("nach dem Scannen") { fake.group(chat)?.name == "Geheim" }
    }

    // --- Funde der Schlussprüfung ---

    /** Zählt, was der Server an dieses Handy schickt, auch was die App nie anzeigt. */
    private fun Device.countIncoming(): Set<String> = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().also { ids ->
        api.onIncoming = { if (it is ServerFrame.Deliver) ids += it.id; it }
    }

    /** Schickt an der App vorbei in den Einzelchat. */
    private fun Device.direct(to: String, id: String, content: Content) = store.transaction {
        store.saveMessage(StoredMessage(id, to, true, content, MessageState.WAITING, 1, true))
        store.putOutbox(OutboxItem(id, to, null))
    }

    private fun Device.groupContents() = opened.filter { "\"t\":\"group\"" in it }

    /** Anna hat den falschen Schlüssel für uwe im Einzelchat bestätigt, und in der Gruppe wartet etwas. */
    private suspend fun ServerTest.waitingForImpostor(scope: CoroutineScope, all: List<Device>, chat: String): Device {
        val anna = all[0]
        val fake = impostor(all[2], scope)
        fake.client.addContact("anna")
        anna.client.sendText("uwe", "Hallo?")
        eventually("neuer Schlüssel") { anna.store.contact("uwe")!!.pendingIdentityKey != null }
        assertTrue(anna.client.confirmNewKey("uwe"))
        eventually("Einzelchat") { "Hallo?" in fake.texts("anna") }
        val id = anna.client.sendText(chat, "geheim")
        eventually("wartet") { anna.stateFor(chat, id, "uwe") == MessageState.BLOCKED_GROUP_KEY }
        return fake
    }

    @Test
    fun entferntesMitgliedBekommtNichtsWartendes() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val stolen = device("eve").start(scope).let { bob.api.keyBundle("eve") }
        bob.api.onBundle = {
            if (it.identityKey.contentEquals(uwe.key)) KeyBundle(
                it.accountId, stolen.identityKey, stolen.registrationId, stolen.signedPreKey, stolen.kyberPreKey, null,
            ) else it
        }
        val id = bob.client.sendText(chat, "geheim")
        eventually("angehalten") { bob.stateFor(chat, id, "uwe") == MessageState.BLOCKED_GROUP_KEY }
        val arrived = uwe.countIncoming()
        val before = arrived.size
        anna.client.removeMember(chat.substring(1), "uwe")
        eventually("entfernt") { bob.group(chat)!!.members == listOf("anna", "bob") }
        eventually("nichts wartet mehr") { bob.store.outbox().isEmpty() }
        bob.client.resend(id)
        val later = bob.client.sendText(chat, "weiter")
        eventually("bob sendet weiter") { bob.stateFor(chat, later, "anna") == MessageState.DELIVERED }
        assertEquals(MessageState.NOT_DELIVERED, bob.stateFor(chat, id, "uwe"))
        // Nur die Nachricht der Verwalterin, die uwes echten Schlüssel hat.
        eventually("uwe erfährt es") { uwe.group(chat)!!.status == GroupStatus.REMOVED }
        assertEquals(before + 1, arrived.size)
    }

    @Test
    fun entferntesFalschesHandyErfaehrtNichts() = e2e { scope ->
        val (all, chat) = trio(scope)
        val anna = all[0]
        val fake = waitingForImpostor(scope, all, chat)
        anna.client.removeMember(chat.substring(1), "uwe")
        anna.client.sendText("uwe", "danach")
        eventually("Einzelchat") { "danach" in fake.texts("anna") }
        assertEquals(emptyList(), fake.groupContents())
        assertTrue(anna.store.outbox().none { it.chat == "uwe" })
    }

    @Test
    fun versteckteGruppeLoeschenVerraetNichts() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob) = all
        val fake = waitingForImpostor(scope, all, chat)
        anna.store.setHidden(chat, true)
        anna.client.deleteHidden()
        anna.client.sendText("uwe", "danach")
        eventually("Einzelchat") { "danach" in fake.texts("anna") }
        assertEquals(emptyList(), fake.groupContents())
        eventually("bob verwaltet") { bob.group(chat)!!.admin == "bob" }
    }

    /** Ist die Gruppe gelöscht, prüft niemand mehr den Schlüssel. Ein neuer bekommt davon nichts. */
    @Test
    fun abschiedGehtNichtAnEinSpaeteresFalschesHandy() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, _, uwe) = all
        anna.stop()
        anna.client.declineGroup(chat.substring(1))
        val fake = impostor(uwe, scope)
        fake.client.addContact("anna")
        anna.start(scope)
        eventually("neuer Schlüssel") { anna.store.contact("uwe")!!.pendingIdentityKey != null }
        assertTrue(anna.client.confirmNewKey("uwe"))
        anna.client.sendText("uwe", "danach")
        eventually("Einzelchat") { "danach" in fake.texts("anna") }
        assertEquals(emptyList(), fake.groupContents())
    }

    @Test
    fun wiederHinzufuegenMachtFalschenSchluesselNichtEcht() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val id = chat.substring(1)
        waitingForImpostor(scope, all, chat)
        anna.client.removeMember(id, "uwe")
        anna.client.addMembers(id, listOf("uwe"))
        eventually("wieder dabei") { bob.group(chat)!!.revision == anna.group(chat)!!.revision }
        assertEquals(uwe.mark, bob.keys(chat)["uwe"])
        assertEquals(uwe.mark, anna.keys(chat)["uwe"])
    }

    /** Der Server nennt wieder den echten Schlüssel, aber die Fälschung kommt noch über die alte Sitzung. */
    @Test
    fun alteSitzungDesFalschenHandysZaehltNicht() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (_, bob, uwe) = all
        val id = chat.substring(1)
        val real = bob.api.keyBundle("uwe")
        val fake = impostor(uwe, scope, "bob")
        fake.client.sendText("bob", "hallo")
        eventually("Sitzung") { "hallo" in bob.texts("uwe") }
        val held = bob.client.sendText(chat, "wartet")
        eventually("angehalten") { bob.stateFor(chat, held, "uwe") == MessageState.BLOCKED_GROUP_KEY }
        bob.api.onBundle = { if (it.identityKey.contentEquals(fake.key)) real else it }
        clock.now = clock.now.plusSeconds(3_700)
        bob.client.sendText(chat, "noch eine")
        eventually("echter Schlüssel") { bob.store.contact("uwe")!!.pendingIdentityKey.contentEquals(uwe.key) }
        fake.forge("bob", id, "f1", Content.Text("falsch"))
        fake.forge("bob", id, "f2", Content.GroupLeave)
        fake.direct("bob", "f3", Content.Reaction("", null, name = "Falsch"))
        fake.direct("bob", "f4", Content.Timer(60))
        fake.client.sendText("bob", "danach")
        eventually("angekommen") { "danach" in bob.texts("uwe") }
        assertFalse(bob.groupTexts(chat).any { it.second == "falsch" })
        assertTrue(bob.client.verifyScan("uwe", uwe.key))
        assertFalse(bob.groupTexts(chat).any { it.second == "falsch" })
        assertNotEquals("Falsch", bob.store.contact("uwe")!!.name)
        assertNull(bob.store.contact("uwe")!!.timer)
        assertTrue("uwe" in bob.group(chat)!!.members)
        assertTrue(bob.store.messages("?vouch:$id:uwe").isEmpty())
    }

    @Test
    fun vorabGeschickteFaelschungWartetAuch() = e2e { scope ->
        val (anna, bob, uwe) = people(scope, "anna", "bob", "uwe")
        val chat = anna.client.createGroup("Runde", listOf("bob"))
        val id = chat.substring(1)
        eventually("Gruppe da") { bob.group(chat) != null }
        val fake = impostor(uwe, scope, "bob")
        fake.forge("bob", id, "f1", Content.Text("falsch"))
        fake.client.sendText("bob", "danach")
        eventually("angekommen") { "danach" in bob.texts("uwe") }
        anna.client.addMembers(id, listOf("uwe"))
        eventually("uwe dabei") { "uwe" in bob.group(chat)!!.members }
        assertTrue(bob.groupTexts(chat).isEmpty())
        assertEquals(1, bob.store.messages("?vouch:$id:uwe").size)
    }

    // --- Was bis zur Bestätigung eines Schlüssels wartet ---

    private fun waitingName(id: String, name: String, sender: String) =
        StoredMessage(id, "?key:uwe", false, Content.Reaction("", null, name = name), MessageState.RECEIVED, 1, true, sender = sender)

    @Test
    fun flutUnterFalschemSchluesselNimmtDemEchtenNichtDenPlatz() = e2e { scope ->
        val (bob, uwe) = people(scope, "bob", "uwe")
        val eve = device("eve").start(scope)
        for (n in 1..100) bob.store.saveMessage(waitingName("e$n", "Falsch $n", "3 " + eve.mark))
        val phone = impostor(uwe, scope, "bob")
        phone.direct("bob", "n1", Content.Reaction("", null, name = "Uwe vom Neuen"))
        phone.client.sendText("bob", "danach")
        eventually("angekommen") { "danach" in bob.texts("uwe") }
        assertNotEquals("Uwe vom Neuen", bob.store.contact("uwe")!!.name)
        assertTrue(bob.client.confirmNewKey("uwe"))
        assertEquals("Uwe vom Neuen", bob.store.contact("uwe")!!.name)
        assertTrue(bob.store.reactions("?key:uwe").isEmpty())
    }

    /** Bis 1.17 konnte ein Eintrag beim falschen Schlüssel stehen. Lieber kommt der Name erst mit der nächsten Änderung. */
    @Test
    fun alteintragOhneMarkeVerfaellt() = e2e { scope ->
        val (bob, uwe) = people(scope, "bob", "uwe")
        val phone = impostor(uwe, scope, "bob")
        phone.client.sendText("bob", "danach")
        eventually("angekommen") { "danach" in bob.texts("uwe") }
        val key = bob.store.reactions("?key:uwe").single().sender!!.substringAfter(' ')
        bob.store.saveMessage(waitingName("alt", "Falsch", key))
        bob.store.saveMessage(waitingName("alt2", "Falsch", "2 $key"))
        assertTrue(bob.client.confirmNewKey("uwe"))
        assertNotEquals("Falsch", bob.store.contact("uwe")!!.name)
        assertTrue(bob.store.reactions("?key:uwe").isEmpty())
    }

    /** Sonst glaubt der andere, dass sich hier alles löscht, und niemand merkt es. */
    @Test
    fun verfallenerTimerHinterlaesstEinenHinweis() = e2e { scope ->
        val (bob, uwe) = people(scope, "bob", "uwe")
        val phone = impostor(uwe, scope, "bob")
        phone.client.sendText("bob", "danach")
        eventually("angekommen") { "danach" in bob.texts("uwe") }
        val key = bob.store.reactions("?key:uwe").single().sender!!.substringAfter(' ')
        bob.store.saveMessage(StoredMessage("alt", "?key:uwe", false, Content.Timer(60), MessageState.RECEIVED, 1, true, sender = "2 $key"))
        assertTrue(bob.client.confirmNewKey("uwe"))
        assertNull(bob.store.contact("uwe")!!.timer)
        val hint = bob.store.messages("uwe").single { it.content == Content.GroupNotice(Content.GroupChange.TIMER_UNSURE) }
        assertFalse(hint.read)
        assertTrue(bob.store.messages("?key:uwe").isEmpty())
    }

    @Test
    fun werNachDemUpdateZuerstSchreibtBekommtAngabenTrotzdem() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob) = all
        anna.client.sendText(chat, "eins")
        eventually("eins da") { bob.groupTexts(chat).size == 1 }
        // Bis hierher 1.14.
        bob.store.transaction { bob.store.saveGroup(bob.group(chat)!!.copy(keys = emptyMap())) }
        bob.store.transaction { bob.store.saveGroupPeer(GroupPeer(chat.substring(1), "anna")) }
        bob.client.sendText(chat, "ich zuerst")
        eventually("anna liest") { "bob" to "ich zuerst" in anna.groupTexts(chat) }
        anna.client.sendText(chat, "zwei")
        eventually("zwei da") { "anna" to "zwei" in bob.groupTexts(chat) }
        assertEquals(all.associate { it.name to it.mark }, bob.keys(chat))
    }

    @Test
    fun ausgeblendeterHinweisVerdecktKeinenAnderen() = e2e { scope ->
        val (anna, bob, eve, uwe) = people(scope, "anna", "bob", "eve", "uwe")
        val chat = anna.client.createGroup("Runde", listOf("bob", "eve", "uwe"))
        val id = chat.substring(1)
        eventually("Gruppe da") { uwe.group(chat) != null }
        for ((device, n) in listOf(bob to 5, eve to 6)) {
            uwe.store.transaction { uwe.store.saveGroupPeer(GroupPeer(id, device.name, mapOf("uwe" to fingerprint(byteArrayOf(n.toByte()))))) }
        }
        val first = uwe.client.groupWarnings(id).single()
        assertEquals("bob", first.reporter)
        uwe.client.dismissWarning(id, first)
        val second = uwe.client.groupWarnings(id).single()
        assertEquals("eve", second.reporter)
        uwe.client.dismissWarning(id, second)
        assertTrue(uwe.client.groupWarnings(id).isEmpty())
    }

    @Test
    fun alteAngabeErsetztKeineNeuere() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        var late: ServerFrame? = null
        bob.api.onIncoming = { if (it is ServerFrame.Deliver && it.from == "anna" && late == null) { late = it; null } else it }
        anna.client.sendText(chat, "zurückgehalten")
        eventually("abgefangen") { late != null }
        val fake = impostor(uwe, scope)
        assertTrue(anna.client.verifyScan("uwe", fake.key))
        eventually("neue Angabe") { bob.keys(chat)["uwe"] == fake.mark }
        bob.api.onIncoming = { if (it is ServerFrame.Deliver && it.from == "anna") late else it }
        anna.client.sendText("bob", "Auslöser")
        eventually("alte Nachricht da") { "anna" to "zurückgehalten" in bob.groupTexts(chat) }
        assertEquals(fake.mark, bob.keys(chat)["uwe"])
    }

    @Test
    fun angabeWaehrendDesHochladensHaeltNochAn() = e2e { scope ->
        val (all, chat) = trio(scope)
        val bob = all[1]
        val wrong = bob.keys(chat) + ("anna" to fingerprint(byteArrayOf(5)))
        bob.api.duringUpload = { bob.store.saveGroup(bob.group(chat)!!.copy(keys = wrong)) }
        val id = bob.client.sendImage(chat, ByteArray(100), 1, 1)
        // An anna geht es zuerst, für sie wird hochgeladen.
        eventually("angehalten") { bob.stateFor(chat, id, "anna") == MessageState.BLOCKED_GROUP_KEY }
        eventually("uwe hat es") { bob.stateFor(chat, id, "uwe") == MessageState.DELIVERED }
    }

    /** Beim Entfernen war der Schlüssel noch unbekannt. Der erste Abruf liefert einen falschen. */
    @Test
    fun wartendesAnEhemaligeVerfaelltBeimErstenFalschenSchluessel() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        bob.api.onBundle = { if (it.identityKey.contentEquals(uwe.key)) throw IOException("kein Netz") else it }
        val id = bob.client.sendText(chat, "geheim")
        anna.client.removeMember(chat.substring(1), "uwe")
        eventually("entfernt") { "uwe" !in bob.group(chat)!!.members }
        val fake = impostor(uwe, scope)
        bob.api.onBundle = { it }
        bob.client.retryNow()
        eventually("verfallen") { bob.stateFor(chat, id, "uwe") == MessageState.NOT_DELIVERED }
        assertTrue(bob.store.outbox().none { it.chat == "uwe" })
        assertEquals(emptyList(), fake.groupContents())
    }

    @Test
    fun wiederEchterSchluesselLoestDenHalt() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (_, bob, uwe) = all
        talk(chat, bob, uwe)
        val real = bob.api.keyBundle("uwe")
        val fake = impostor(uwe, scope, "bob")
        fake.client.sendText("bob", "hallo")
        eventually("falscher Schlüssel") { bob.store.contact("uwe")!!.pendingIdentityKey != null }
        val held = bob.client.sendText(chat, "wartet")
        eventually("angehalten") { bob.stateFor(chat, held, "uwe") == MessageState.BLOCKED_GROUP_KEY }
        bob.api.onBundle = { if (it.identityKey.contentEquals(fake.key)) real else it }
        clock.now = clock.now.plusSeconds(3_700)
        bob.client.sendText(chat, "noch eine")
        eventually("wieder der echte") { bob.store.contact("uwe")!!.pendingIdentityKey == null }
        assertTrue(bob.store.contact("uwe")!!.identityKey.contentEquals(uwe.key))
        assertEquals(KeyStanding.MATCHES, keyStanding(bob.group(chat)!!, bob.store.contact("uwe")))
        assertEquals(emptyList(), fake.groupContents())
    }

    // --- Vergleichen ---

    /** Wie [forge], aber mit einer erfundenen Angabe. */
    private suspend fun Device.claim(to: String, chat: String, id: String, keys: Map<String, String>) {
        val content = Content.InGroup(chat.substring(1), id, Content.Text("Angabe $id"), keys = keys, revision = 99)
        store.transaction {
            store.saveMessage(StoredMessage(id, to, true, content, MessageState.WAITING, 1, true))
            store.putOutbox(OutboxItem(id, to, null))
        }
        client.sendText(to, "weiter")
    }

    @Test
    fun getaeuschterVerwalterFaelltAuf() = e2e { scope ->
        val (anna, bob, uwe, eve) = listOf("anna", "bob", "uwe", "eve").map { device(it).start(scope) }
        val stolen = anna.api.keyBundle("eve")
        anna.client.addContact("bob")
        bob.client.addContact("anna")
        assertTrue(bob.client.addContact("uwe", uwe.key).verified)
        anna.api.onBundle = {
            if (it.identityKey.contentEquals(uwe.key)) KeyBundle(
                it.accountId, stolen.identityKey, stolen.registrationId, stolen.signedPreKey, stolen.kyberPreKey, null,
            ) else it
        }
        anna.client.addContact("uwe")
        val chat = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        val id = chat.substring(1)
        eventually("Gruppe da") { bob.group(chat) != null }
        val warning = KeyWarning("uwe", "anna", eve.mark, uwe.mark)
        assertEquals(listOf(warning), bob.client.groupWarnings(id))
        val sent = bob.client.sendText(chat, "geht trotzdem")
        eventually("nicht angehalten") { bob.stateFor(chat, sent, "uwe") == MessageState.DELIVERED }

        bob.client.dismissWarning(id, warning)
        assertTrue(bob.client.groupWarnings(id).isEmpty())
        // Eine neue Abweichung zeigt sich wieder.
        val other = fingerprint(byteArrayOf(5))
        anna.claim("bob", chat, "a1", mapOf("uwe" to other))
        eventually("neuer Hinweis") { bob.client.groupWarnings(id) == listOf(KeyWarning("uwe", "anna", other, uwe.mark)) }
    }

    @Test
    fun falscherSchluesselFuerMichWirdSofortGemeldet() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val id = chat.substring(1)
        talk(chat, bob, uwe)
        val wrong = fingerprint(byteArrayOf(5))
        bob.claim("uwe", chat, "b1", mapOf("anna" to anna.mark, "uwe" to wrong, "eve" to wrong))
        eventually("Hinweis") { uwe.client.groupWarnings(id) == listOf(KeyWarning("uwe", "bob", wrong, uwe.mark)) }
        assertEquals(setOf("anna", "uwe"), uwe.store.groupPeer(id, "bob")!!.report!!.keys)
        // Angehalten wird dadurch nichts.
        talk(chat, uwe, bob)
        // Wer nicht dabei ist, kann nichts behaupten.
        val eve = device("eve").start(scope)
        eve.client.addContact("anna")
        eve.claim("anna", chat, "e1", mapOf("anna" to wrong))
        eve.client.sendText("anna", "danach")
        eventually("angekommen") { "danach" in anna.texts("eve") }
        assertTrue(anna.client.groupWarnings(id).isEmpty())
    }

    @Test
    fun angabeReistNurEinmalMitUndVerraetNichts() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        val id = chat.substring(1)
        talk(chat, bob, uwe)
        eventually("Angaben getauscht") { listOf(bob to "uwe", uwe to "bob").all { (a, b) -> a.store.groupPeer(id, b)?.report?.size == 3 } }
        talk(chat, bob, uwe)
        val told = bob.store.groupPeer(id, "uwe")!!
        bob.store.transaction { bob.store.saveGroupPeer(told.copy(toldAt = 5)) }
        assertTrue(bob.client.verify("anna", anna.key))
        bob.client.setBlocked("anna", true)
        val quiet = bob.client.sendText(chat, "ohne Angabe")
        eventually("zugestellt") { bob.stateFor(chat, quiet, "uwe") == MessageState.DELIVERED }
        bob.client.setBlocked("anna", false)
        assertEquals(told.copy(toldAt = 5), bob.store.groupPeer(id, "uwe"))
        // Kommt jemand dazu, reist sie wieder einmal mit.
        val eve = device("eve").start(scope)
        anna.client.addContact("eve")
        eve.client.addContact("anna")
        anna.client.addMembers(id, listOf("eve"))
        eventually("eve dabei") { bob.group(chat)!!.members.size == 4 && uwe.group(chat)!!.members.size == 4 }
        bob.client.sendText(chat, "Hallo eve")
        eventually("eve liest") { "bob" to "Hallo eve" in eve.groupTexts(chat) }
        bob.client.sendText(chat, "noch mal")
        eventually("neue Angabe") { uwe.store.groupPeer(id, "bob")!!.report!!.keys.contains("eve") }
    }

    /** Eine nicht zugestellte Nachricht nimmt ihre Angabe mit ins Leere. */
    @Test
    fun verloreneAngabeKommtNochEinmal() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (_, bob, uwe) = all
        val id = chat.substring(1)
        talk(chat, bob, uwe)
        uwe.stop()
        bob.store.transaction { bob.store.saveGroupPeer(bob.store.groupPeer(id, "uwe")!!.copy(told = null)) }
        val lost = bob.client.sendText(chat, "geht verloren")
        eventually("angenommen") { bob.stateFor(chat, lost, "uwe") == MessageState.SENT && bob.store.groupPeer(id, "uwe")!!.told != null }
        Accounts(db, clock, NameHash.load(dir)).revoke("uwe")
        bob.client.networkChanged()
        eventually("nicht zugestellt") { bob.stateFor(chat, lost, "uwe") == MessageState.NOT_DELIVERED }
        assertNull(bob.store.groupPeer(id, "uwe")!!.told)
    }

    @Test
    fun spaetesUpdateBekommtAngabenDesVerwalters() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob) = all
        val id = chat.substring(1)
        anna.client.sendText(chat, "eins")
        eventually("eins da") { bob.groupTexts(chat).size == 1 }
        // Bis hierher lief auf bobs Handy 1.14: Es hat nichts gespeichert und nie etwas angegeben.
        bob.store.transaction { bob.store.saveGroup(bob.group(chat)!!.copy(keys = emptyMap())) }
        anna.client.sendText(chat, "zwei")
        eventually("zwei da") { bob.groupTexts(chat).size == 2 }
        assertTrue(bob.keys(chat).isEmpty(), "höchstens einmal am Tag")
        clock.now = clock.now.plusSeconds(25 * 3_600)
        anna.client.sendText(chat, "drei")
        eventually("drei da") { bob.groupTexts(chat).size == 3 }
        assertEquals(all.associate { it.name to it.mark }, bob.keys(chat))
        assertNull(bob.store.groupPeer(id, "anna")?.dismissed)
    }
}
