package de.kumpelfunk.server

import de.kumpelfunk.core.call.CallState
import de.kumpelfunk.core.call.CallVoice
import de.kumpelfunk.core.call.Calls
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.HttpServerApi
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.wire.RelayResponse
import java.time.Clock
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test

/** Zwei Konten telefonieren über den echten Server. Nur der Ton ist nachgestellt. */
class CallsTest {
    /** Wie in echt steht der Ton auf beiden Seiten erst, wenn der Anrufer die Antwort bekommen hat. */
    private class FakeVoice(val events: CallVoice.Events, val gate: CompletableDeferred<Unit>?, val answering: CopyOnWriteArrayList<FakeVoice>) : CallVoice {
        override var muted = false
        @Volatile var closed = false
        @Volatile var accepted: String? = null
        override suspend fun offer(): String { gate?.await(); return "angebot" }
        override suspend fun answer(offer: String): String = "antwort auf $offer".also { answering += this }
        override suspend fun accept(answer: String) {
            accepted = answer
            (answering.filter { !it.closed } + this).forEach { it.events.connected() }
        }
        override fun close() { closed = true }
    }

    private class Phone(test: ServerTest, scope: CoroutineScope, answering: CopyOnWriteArrayList<FakeVoice>, clock: Clock = test.clock) {
        val store = InMemoryKumpelfunkStore()
        val client = KumpelfunkClient(
            store, SignalCryptoEngine(store, clock), HttpServerApi(test.http) { "http://localhost" }, InMemoryImageFiles(), clock,
        )
        val voices = CopyOnWriteArrayList<FakeVoice>()
        var gate: CompletableDeferred<Unit>? = null
        var busy = false
        val calls = Calls(
            client, scope, { _: RelayResponse, events -> FakeVoice(events, gate, answering).also(voices::add) },
            { System.nanoTime() / 1_000_000 }, { busy },
        )
        val state get() = calls.state.value
        val id get() = (state as CallState.Call).id
        fun notices(chat: String): List<StoredMessage> = store.messages(chat).filter { it.content is Content.CallNotice }
    }

    private fun calling(
        relay: Relay? = Relay(listOf("turn:beispiel.de"), "geheim"), annasClock: Duration = Duration.ZERO, block: suspend (anna: Phone, bob: Phone) -> Unit,
    ) = serverTest(relay = relay) {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        try {
            val answering = CopyOnWriteArrayList<FakeVoice>()
            val anna = Phone(this, scope, answering, Clock.offset(clock, annasClock))
            val bob = Phone(this, scope, answering)
            anna.client.register(invite(), "anna")
            bob.client.register(invite(), "bob")
            for (phone in listOf(anna, bob)) scope.launch { phone.client.run() }
            anna.client.addContact("bob")
            bob.client.addContact("anna")
            block(anna, bob)
        } finally {
            scope.cancel()
        }
    }

    private suspend fun eventually(what: String, condition: () -> Boolean) = withContext(Dispatchers.Default) {
        withTimeoutOrNull(10_000) { while (!condition()) delay(10); true } ?: error("nicht eingetreten: $what")
    }

    @Test
    fun anrufenAnnehmenSprechenAuflegen() = calling { anna, bob ->
        assertTrue(anna.calls.dial("bob"))
        eventually("klingelt") { bob.state is CallState.Incoming }
        eventually("Anna weiß es") { (anna.state as? CallState.Calling)?.ringing == true }
        assertTrue(bob.voices.isEmpty(), "Mikrofon vor dem Annehmen")
        bob.calls.accept(bob.id)
        eventually("sprechen") { anna.state is CallState.Active && bob.state is CallState.Active }
        assertEquals("antwort auf angebot", anna.voices.single().accepted)
        anna.calls.setMuted(true)
        eventually("stumm") { anna.voices.single().muted && anna.calls.muted.value }
        bob.calls.hangUp(bob.id)
        eventually("beide fertig") { anna.state is CallState.Ended && bob.state is CallState.Ended }
        eventually("Mikrofone frei") { (anna.voices + bob.voices).all { it.closed } }
        eventually("Einträge") { anna.notices("bob").size == 1 && bob.notices("anna").size == 1 }
        val notice = anna.notices("bob").single()
        assertEquals(EndReason.HANGUP, (notice.content as Content.CallNotice).reason)
        assertTrue(notice.outgoing && notice.read && bob.notices("anna").single().read)
        anna.calls.dismiss()
        eventually("weg") { anna.state is CallState.Idle }
        // Der nächste Anruf beginnt nicht stumm.
        assertTrue(anna.calls.dial("bob"))
        eventually("neu") { anna.voices.size == 2 }
        assertFalse(anna.calls.muted.value)
    }

    @Test
    fun verpassterAnrufMeldetSichAlsUngelesen() = calling { anna, bob ->
        val news = CopyOnWriteArrayList<StoredMessage>()
        val listener = CoroutineScope(Dispatchers.Unconfined).launch { bob.client.incoming.collect(news::add) }
        anna.calls.dial("bob")
        eventually("klingelt") { bob.state is CallState.Incoming }
        anna.calls.hangUp(anna.id)
        eventually("aus") { bob.state is CallState.Idle }
        eventually("Eintrag") { bob.notices("anna").size == 1 && news.size == 1 }
        assertFalse(bob.notices("anna").single().read)
        assertEquals(EndReason.MISSED, (news.single().content as Content.CallNotice).reason)
        listener.cancel()
    }

    @Test
    fun auflegenWaehrendDesVerbindensGibtDasMikrofonFrei() = calling { anna, bob ->
        anna.gate = CompletableDeferred()
        anna.calls.dial("bob")
        eventually("Ton offen") { anna.voices.size == 1 }
        anna.calls.hangUp(anna.id)
        eventually("Ton zu") { anna.voices.single().closed }
        anna.gate!!.complete(Unit)
        delay(300)
        assertTrue(bob.state is CallState.Idle)
        assertTrue(bob.notices("anna").isEmpty())
    }

    @Test
    fun besetztAmNormalenTelefon() = calling { anna, bob ->
        bob.busy = true
        anna.calls.dial("bob")
        eventually("besetzt") { (anna.state as? CallState.Ended)?.reason == EndReason.BUSY }
        eventually("verpasst") { bob.notices("anna").size == 1 }
    }

    @Test
    fun gleichzeitigAnrufenVerbindet() = calling { anna, bob ->
        anna.calls.dial("bob")
        bob.calls.dial("anna")
        eventually("verbunden oder klingelt") {
            // Kam ein Anruf an, bevor der andere wählte, klingelt es dort ganz normal.
            if (anna.state is CallState.Incoming) anna.calls.accept(anna.id)
            if (bob.state is CallState.Incoming) bob.calls.accept(bob.id)
            anna.state is CallState.Active && bob.state is CallState.Active
        }
        assertEquals((anna.state as CallState.Call).id, (bob.state as CallState.Call).id)
        eventually("nur ein Ton je Handy") { listOf(anna, bob).all { phone -> phone.voices.count { !it.closed } == 1 } }
    }

    @Test
    fun falschGestellteUhrVerhindertKeinenAnruf() {
        for (minutes in listOf(-10L, 10L)) calling(annasClock = Duration.ofMinutes(minutes)) { anna, bob ->
            anna.calls.dial("bob")
            eventually("klingelt bei $minutes Minuten") { bob.state is CallState.Incoming }
        }
    }

    @Test
    fun blockierenBeendetDasGespraech() = calling { anna, bob ->
        anna.calls.dial("bob")
        eventually("klingelt") { bob.state is CallState.Incoming }
        anna.client.setBlocked("bob", true)
        eventually("beendet") { anna.state is CallState.Ended && anna.voices.all { it.closed } }
    }

    @Test
    fun ohneVermittlerEndetDerAnrufSofort() = calling(relay = null) { anna, _ ->
        anna.calls.dial("bob")
        eventually("gescheitert") { (anna.state as? CallState.Ended)?.reason == EndReason.FAILED }
        assertTrue(anna.calls.unavailable.value)
        assertTrue(anna.voices.isEmpty())
    }

    @Test
    fun werKeinKontaktIstLaesstSichNichtAnrufen() = calling { anna, _ ->
        anna.client.setBlocked("bob", true)
        assertFalse(anna.calls.dial("bob"))
        assertFalse(anna.calls.dial("niemand"))
        assertTrue(anna.state is CallState.Idle && anna.voices.isEmpty())
    }

    @Test
    fun eintragVerschwindetMitDemTimerUndLaesstSichNichtFaelschen() = calling { anna, bob ->
        anna.client.setTimer("bob", 60)
        eventually("Timer") { bob.store.contact("anna")?.timer == 60 }
        anna.client.noteCall("bob", true, EndReason.HANGUP, 5)
        assertTrue(anna.notices("bob").single().expiresAt != null)
        anna.store.saveMessage(anna.notices("bob").single().copy(id = "falsch", state = de.kumpelfunk.core.store.MessageState.WAITING))
        anna.store.putOutbox(de.kumpelfunk.core.store.OutboxItem("falsch", "bob", null))
        anna.client.sendText("bob", "danach")
        eventually("angekommen") { bob.store.messages("anna").any { (it.content as? Content.Text)?.text == "danach" } }
        assertTrue(bob.notices("anna").isEmpty())
    }
}
