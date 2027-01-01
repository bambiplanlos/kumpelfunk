package de.kumpelfunk.server

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.store.MessageState
import java.io.ByteArrayInputStream
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class InterestsEndToEndTest {
    private fun Device.of(name: String) = store.contact(name)?.interests.orEmpty()

    @Test
    fun kontakteBekommenSieUndDasLeeren() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        settled(anna, bob)
        anna.client.setInterests(listOf(" Angeln ", "angeln", "", "Kino\u202E", "x".repeat(30), "a", "b", "c"))
        assertEquals(listOf("Angeln", "Kino", "x".repeat(20), "a", "b"), anna.store.interests())
        eventually("da") { bob.of("anna") == anna.store.interests() }
        assertTrue(bob.store.messages("anna").isEmpty())
        anna.client.setInterests(emptyList())
        eventually("weg") { bob.of("anna").isEmpty() }
        settled(anna, bob)
        assertTrue(anna.store.reactions("!interests").isEmpty())
    }

    @Test
    fun neuerKontaktBekommtSieErstNachDemAnnehmen() = e2e { scope ->
        val anna = device("anna").start(scope)
        val eva = device("eva").start(scope)
        anna.client.setInterests(listOf("Angeln"))
        eva.client.setInterests(listOf("Kino"))
        eva.client.addContact("anna")
        eva.client.sendText("anna", "hallo")
        eventually("Anfrage") { anna.texts("eva").isNotEmpty() && anna.of("eva") == listOf("Kino") }
        settled(anna, eva)
        assertTrue(eva.opened.none { "Angeln" in it })
        assertNull(anna.store.contact("eva")!!.addedAt)
        anna.client.acceptRequest("eva")
        eventually("angenommen") { eva.of("anna") == listOf("Angeln") }
        assertEquals(clock.millis(), anna.store.contact("eva")!!.addedAt)
    }

    @Test
    fun versteckteUndBlockierteBekommenNichtsNeuesAberDasLeeren() = e2e { scope ->
        val (anna, bob, uwe, eva) = people(scope, "anna", "bob", "uwe", "eva")
        settled(anna, bob, uwe, eva)
        anna.client.setHidden("eva", true)
        anna.client.setInterests(listOf("Angeln"))
        eventually("da") { bob.of("anna").isNotEmpty() && uwe.of("anna").isNotEmpty() }
        settled(anna, bob, uwe)
        assertTrue(eva.of("anna").isEmpty())
        anna.client.setBlocked("uwe", true)
        anna.client.setInterests(listOf("Kino"))
        eventually("neu") { bob.of("anna") == listOf("Kino") }
        settled(anna, bob)
        assertEquals(listOf("Angeln"), uwe.of("anna"))
        anna.client.setInterests(emptyList())
        eventually("weg") { bob.of("anna").isEmpty() && uwe.of("anna").isEmpty() }
        assertTrue(eva.opened.none { "interests" in it })
        anna.client.setInterests(listOf("Sport"))
        anna.client.setHidden("eva", false)
        eventually("wieder sichtbar") { eva.of("anna") == listOf("Sport") }
    }

    @Test
    fun leerenGehtNichtVerlorenWennGleichNeueFolgen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.setInterests(listOf("Angeln"))
        eventually("da") { bob.of("anna").isNotEmpty() }
        settled(anna, bob)
        anna.stop()
        anna.client.setInterests(emptyList())
        anna.client.setHidden("bob", true)
        anna.client.setInterests(listOf("Kino"))
        anna.start(scope)
        eventually("weg") { bob.of("anna").isEmpty() }
    }

    @Test
    fun sicherungBehaeltInteressenAberKeineVergangenenTreffen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val now = clock.millis()
        bob.client.setInterests(listOf("Kino"))
        anna.client.setInterests(listOf("Angeln"))
        anna.client.proposeMeeting("bob", Meeting("früher", now - 1), "früher")
        val id = anna.client.proposeMeeting("bob", Meeting("später", now + 1), "später")
        eventually("da") { anna.of("bob").isNotEmpty() && bob.received("anna").size == 2 }
        for (message in bob.received("anna")) bob.client.answerMeeting("anna", message.id, true)
        eventually("Antworten") { anna.store.reactions("bob").count { (it.content as? Content.Reaction)?.answer != null } == 2 }
        settled(anna, bob)
        val file = anna.backup()
        val neu = empty("anna")
        neu.backups.restore(ByteArrayInputStream(file), testCode)
        assertEquals(listOf("Angeln"), neu.store.interests())
        assertEquals(listOf("Kino"), neu.of("bob"))
        assertNotNull(neu.store.contact("bob")!!.addedAt)
        assertEquals(listOf(id), neu.sent("bob").map { it.id })
        assertEquals(1, neu.store.reactions("bob").count { (it.content as? Content.Reaction)?.answer != null })
    }

    @Test
    fun neuesHandyBekommtDenLetztenStand() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        bob.client.sendText("anna", "hallo")
        anna.client.setInterests(listOf("Angeln"))
        eventually("da") { bob.of("anna").isNotEmpty() && anna.texts("bob").isNotEmpty() }
        settled(anna, bob)
        val old = bob.backup()
        anna.client.setInterests(emptyList())
        eventually("weg") { bob.of("anna").isEmpty() }
        settled(anna, bob)
        bob.stop()
        val neu = empty("bob")
        neu.backups.restore(ByteArrayInputStream(old), testCode)
        assertEquals(listOf("Angeln"), neu.of("anna"))
        assertTrue(neu.client.restoreAccount())
        neu.start(scope)
        eventually("auch dort weg") { neu.of("anna").isEmpty() }
    }

    @Test
    fun wartendeGehenNichtAnInzwischenVersteckte() = e2e { scope ->
        val (anna, eva) = people(scope, "anna", "eva")
        settled(anna, eva)
        anna.stop()
        anna.client.setInterests(listOf("Angeln"))
        anna.client.setHidden("eva", true)
        anna.start(scope)
        eventually("nichts wartet") { anna.store.outbox().isEmpty() }
        settled(anna, eva)
        assertTrue(eva.opened.none { "Angeln" in it })
    }

    @Test
    fun umgezogenerKontaktOhneChatVerliertGeleerteWoerter() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.setInterests(listOf("Angeln"))
        eventually("da") { bob.of("anna").isNotEmpty() }
        settled(anna, bob)
        val old = bob.backup()
        anna.client.setInterests(emptyList())
        eventually("weg") { bob.of("anna").isEmpty() }
        settled(anna, bob)
        bob.stop()
        val neu = empty("bob")
        neu.backups.restore(ByteArrayInputStream(old), testCode)
        assertTrue(neu.client.restoreAccount())
        // Anna merkt den Umzug beim Senden, nicht durch eine Nachricht von ihm.
        anna.client.sendText("bob", "na")
        eventually("gesendet") { anna.sent("bob").last().state == MessageState.SENT }
        neu.start(scope)
        eventually("auch dort weg") { neu.texts("anna") == listOf<String?>("na") && neu.of("anna").isEmpty() }
    }

    @Test
    fun nachDemEigenenUmzugGiltUeberallDerEigeneStand() = e2e { scope ->
        val (anna, carl) = people(scope, "anna", "carl")
        settled(anna, carl)
        val old = anna.backup()
        anna.client.setInterests(listOf("Angeln"))
        eventually("da") { carl.of("anna").isNotEmpty() }
        settled(anna, carl)
        anna.stop()
        val neu = empty("anna")
        neu.backups.restore(ByteArrayInputStream(old), testCode)
        assertTrue(neu.client.restoreAccount())
        neu.start(scope)
        eventually("weg, obwohl es keinen Chat gibt") { carl.of("anna").isEmpty() }
    }

    @Test
    fun leerenGiltErstWennEsAngekommenIst() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.setInterests(listOf("Angeln"))
        eventually("da") { bob.of("anna").isNotEmpty() }
        settled(anna, bob)
        bob.stop()
        anna.client.setInterests(emptyList())
        eventually("gesendet") { anna.store.outbox().isEmpty() }
        assertTrue(anna.store.contact("bob")!!.knowsInterests)
        bob.start(scope)
        eventually("angekommen") { !anna.store.contact("bob")!!.knowsInterests }
        assertTrue(bob.of("anna").isEmpty())
        assertTrue(anna.store.reactions("!interests").isEmpty())
    }

    @Test
    fun blockierenVergisstUndAufhebenBringtDenHeutigenStand() = e2e { scope ->
        val (anna, uwe) = people(scope, "anna", "uwe")
        anna.client.setInterests(listOf("Angeln"))
        uwe.client.setInterests(listOf("Sport"))
        eventually("da") { uwe.of("anna").isNotEmpty() && anna.of("uwe").isNotEmpty() }
        settled(anna, uwe)
        anna.client.setBlocked("uwe", true)
        assertTrue(anna.of("uwe").isEmpty())
        anna.client.setInterests(listOf("Kino"))
        anna.client.setBlocked("uwe", false)
        eventually("heutiger Stand") { uwe.of("anna") == listOf("Kino") }
        settled(anna, uwe)
        anna.client.setHidden("uwe", true)
        anna.client.setInterests(listOf("Musik"))
        anna.client.setHidden("uwe", false)
        eventually("nach dem Einblenden") { uwe.of("anna") == listOf("Musik") }
    }

    @Test
    fun werErstSpaeterAktualisiertBekommtSieMitDerNaechstenNachricht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.setInterests(listOf("Angeln"))
        eventually("da") { bob.of("anna").isNotEmpty() }
        settled(anna, bob)
        // Seine alte Version hat sie überlesen.
        bob.store.saveContact(bob.store.contact("anna")!!.copy(interests = emptyList()))
        suspend fun restart() { anna.reopen(); anna.start(scope); anna.client.sendText("bob", "x"); settled(anna, bob) }
        restart()
        assertTrue(bob.of("anna").isEmpty(), "nicht bei jedem Start")
        clock.advance(java.time.Duration.ofDays(8))
        anna.reopen()
        anna.start(scope)
        // Ginge es von allein an alle zugleich, sähe der Server daran, wer die Kontakte sind und wer davon versteckt ist.
        bob.client.sendText("anna", "na")
        eventually("da") { anna.store.messages("bob").any { !it.outgoing } }
        settled(anna, bob)
        assertTrue(bob.of("anna").isEmpty(), "nicht von allein")
        anna.client.sendText("bob", "y")
        eventually("noch einmal") { bob.of("anna") == listOf("Angeln") }
    }

    @Test
    fun eigeneBleibenAuchMitNeuemKonto() = e2e { scope ->
        val anna = device("anna").start(scope)
        anna.client.setInterests(listOf("Angeln"))
        val file = anna.backup()
        anna.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("anna")
        val neu = empty("anna")
        neu.backups.restore(ByteArrayInputStream(file), testCode)
        assertEquals(false, neu.client.restoreAccount())
        neu.client.register(invite(), "anna")
        assertEquals(listOf("Angeln"), neu.store.interests())
    }
}
