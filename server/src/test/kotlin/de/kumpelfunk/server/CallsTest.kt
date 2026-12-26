package de.kumpelfunk.server

import de.kumpelfunk.core.call.CallState
import de.kumpelfunk.core.call.CallVoice
import de.kumpelfunk.core.call.Calls
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.call.VideoView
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
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
            val both = answering.filter { !it.closed } + this
            both.forEach { voice ->
                voice.others = both - voice
                voice.events.connected()
                voice.note?.let(voice::tell)
            }
        }
        @Volatile var camera = false
        @Volatile var sent: Pair<Boolean, Boolean>? = null
        @Volatile var note: String? = null
        @Volatile private var others = emptyList<FakeVoice>()
        @Volatile var opening: CompletableDeferred<Unit>? = null
        /** Die Kamera läuft schon, aber [camera] ist noch nicht zurück. Ein Abbruch kommt dann zu spät. */
        @Volatile var late: CompletableDeferred<Unit>? = null
        override suspend fun camera(on: Boolean) {
            camera = on
            try {
                if (on) {
                    opening?.await()
                    late?.let { withContext(NonCancellable) { it.await() } }
                }
            } catch (e: Exception) {
                camera = false
                throw e
            }
        }
        override fun switchCamera() = Unit
        @Volatile var slow = 0L
        override fun send(on: Boolean, small: Boolean) {
            Thread.sleep(slow)
            sent = on to small
        }
        override fun tell(note: String) {
            this.note = note
            others.forEach { it.events.told(note) }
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
        @Volatile var quiet = false
        val calls = Calls(
            client, scope, { _: RelayResponse, events -> FakeVoice(events, gate, answering).also(voices::add) },
            { System.nanoTime() / 1_000_000 }, { busy }, { quiet },
        )
        @Volatile var run: Job? = null
        private val scope = scope
        fun start() { run = scope.launch { client.run() } }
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
            for (phone in listOf(anna, bob)) phone.start()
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
    fun nichtStoerenBleibtBeimAnruferStill() = calling { anna, bob ->
        bob.quiet = true
        anna.calls.dial("bob")
        eventually("verpasst") { bob.notices("anna").size == 1 }
        assertFalse(bob.notices("anna").single().read)
        delay(500)
        assertTrue(bob.state is CallState.Idle)
        val calling = anna.state as CallState.Calling
        assertTrue(calling.offered && !calling.ringing, "$calling")
    }

    /** So kommt ein Anruf an, wenn die App zu war und Google das Handy weckt. */
    @Test
    fun nichtStoerenGiltAuchNachDemWecken() = calling { anna, bob ->
        bob.run!!.cancelAndJoin()
        bob.quiet = true
        anna.calls.dial("bob")
        eventually("Angebot unterwegs") { (anna.state as? CallState.Calling)?.offered == true }
        delay(500)
        assertTrue(bob.client.fetchOnce(10.seconds))
        eventually("verpasst") { bob.notices("anna").size == 1 }
        delay(500)
        assertTrue(bob.state is CallState.Idle)
        assertEquals(false, (anna.state as CallState.Calling).ringing)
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

    @Test
    fun videoanrufStehtBeiBeidenImChat() = calling { anna, bob ->
        anna.calls.dial("bob", video = true)
        eventually("klingelt") { (bob.state as? CallState.Incoming)?.video == true }
        bob.calls.accept(bob.id)
        eventually("sprechen") { anna.state is CallState.Active && bob.state is CallState.Active }
        anna.calls.hangUp(anna.id)
        eventually("Einträge") { anna.notices("bob").size == 1 && bob.notices("anna").size == 1 }
        for (notice in anna.notices("bob") + bob.notices("anna")) assertTrue((notice.content as Content.CallNotice).video)
    }

    private suspend fun talk(anna: Phone, bob: Phone, video: Boolean = false) {
        for (phone in listOf(anna, bob)) phone.calls.setScreen(visible = true, unlocked = true)
        anna.calls.dial("bob", video)
        eventually("klingelt") { bob.state is CallState.Incoming }
        bob.calls.accept(bob.id)
        eventually("sprechen") { anna.state is CallState.Active && bob.state is CallState.Active }
        eventually("Video möglich") { listOf(anna, bob).all { it.calls.video.value.support == VideoView.Support.YES } }
    }

    @Test
    fun kameraZeigtSichBeimAnderenUndRichtetSichNachDemNetz() = calling { anna, bob ->
        talk(anna, bob)
        assertFalse(anna.voices.single().camera || bob.voices.single().camera)
        anna.calls.setCamera(true)
        eventually("Bild") { bob.calls.video.value.peerCamera && anna.voices.single().camera && anna.voices.single().sent == (true to false) }
        assertFalse(bob.voices.single().camera, "Fremde Kamera schaltet die eigene nicht ein")
        bob.calls.setMobile(true)
        eventually("klein") { anna.voices.single().sent == (true to true) && bob.voices.single().sent == (false to true) }
        bob.calls.setHold(true)
        eventually("angehalten") { anna.voices.single().sent == (false to true) && anna.calls.video.value.held }
        assertTrue(anna.voices.single().camera)
        anna.calls.setScreen(visible = false, unlocked = true)
        eventually("aus") { !anna.voices.single().camera && !bob.calls.video.value.peerCamera }
    }

    @Test
    fun lautsprecherNurNachEigenemTun() = calling { anna, bob ->
        talk(anna, bob)
        assertEquals(listOf(null, null), listOf(anna.calls.loud.value, bob.calls.loud.value))
        anna.calls.setCamera(true)
        eventually("Bild") { bob.calls.video.value.peerCamera }
        assertEquals(anna.id, anna.calls.loud.value)
        assertEquals(null, bob.calls.loud.value)
        anna.calls.hangUp(anna.id)
        eventually("aus") { anna.state is CallState.Ended && bob.state is CallState.Ended && anna.calls.loud.value == null }
        talk(anna, bob, video = true)
        assertEquals(anna.id, anna.calls.loud.value, "per Video angerufen")
        assertEquals(bob.id, bob.calls.loud.value, "Videoanruf angenommen")
    }

    @Test
    fun videoWaehlenZeigtNurDieKameraDesAnrufers() = calling { anna, bob ->
        talk(anna, bob, video = true)
        eventually("Bild") { anna.voices.single().camera && bob.calls.video.value.peerCamera && anna.voices.single().sent == (true to false) }
        assertFalse(bob.voices.single().camera)
    }

    @Test
    fun auflegenSchaltetDieKameraAus() = calling { anna, bob ->
        talk(anna, bob, video = true)
        eventually("an") { anna.voices.single().camera }
        anna.calls.hangUp(anna.id)
        eventually("aus") { anna.voices.single().closed && !anna.calls.video.value.camera }
        anna.calls.dismiss()
        eventually("weg") { anna.state is CallState.Idle }
        anna.calls.dial("bob")
        eventually("neu") { anna.voices.size == 2 }
        assertFalse(anna.calls.video.value.camera)
    }

    @Test
    fun gleichzeitigerAnrufBehaeltNurDieEigeneKamera() = calling { anna, bob ->
        for (phone in listOf(anna, bob)) phone.calls.setScreen(visible = true, unlocked = true)
        anna.calls.dial("bob", video = true)
        bob.calls.dial("anna")
        eventually("verbunden") {
            if (anna.state is CallState.Incoming) anna.calls.accept(anna.id)
            if (bob.state is CallState.Incoming) bob.calls.accept(bob.id)
            anna.state is CallState.Active && bob.state is CallState.Active
        }
        // Wurde Annas Anruf ganz normal angenommen oder ihrer verworfen: Nur ihre Kamera läuft.
        eventually("Annas Bild") { bob.calls.video.value.peerCamera && anna.voices.last().camera }
        assertFalse(bob.voices.any { it.camera })
        assertTrue((anna.state as CallState.Call).video && (bob.state as CallState.Call).video)
    }

    /** Eine veränderte App könnte den Zustandskanal fluten. Kamera und Mikrofon müssen trotzdem sofort ausgehen. */
    @Test
    fun flutVomGegenueberHaeltNichtsAuf() = calling { anna, bob ->
        talk(anna, bob, video = true)
        val voice = anna.voices.single()
        eventually("an") { voice.camera }
        voice.slow = 20
        val flood = CoroutineScope(Dispatchers.Default).launch {
            var on = false
            while (isActive) {
                repeat(100) {
                    on = !on
                    voice.events.told("{\"mobile\":$on}")
                }
                delay(1)
            }
        }
        try {
            delay(1_000)
            anna.calls.setScreen(visible = false, unlocked = true)
            withTimeout(500) { while (voice.camera) delay(5) }
            anna.calls.hangUp(anna.id)
            withTimeout(500) { while (!voice.closed) delay(5) }
        } finally {
            flood.cancel()
        }
    }

    @Test
    fun verlassenBrichtDasOeffnenDerKameraAb() = calling { anna, bob ->
        talk(anna, bob)
        val voice = anna.voices.single()
        voice.opening = CompletableDeferred()
        anna.calls.setCamera(true)
        eventually("öffnet") { voice.camera }
        anna.calls.setScreen(visible = false, unlocked = true)
        eventually("abgebrochen") { !voice.camera }
        assertFalse(anna.calls.video.value.cameraFailed)
        assertTrue(voice.sent?.first != true)
        voice.opening = null
        anna.calls.setScreen(visible = true, unlocked = true)
        anna.calls.setCamera(true)
        eventually("geht wieder") { voice.camera && voice.sent?.first == true }
    }

    /** Nach einem Netzwechsel kommen Auflegen und neuer Anruf in einem Schwung. Dazwischen gibt es keinen Moment ohne Anruf. */
    @Test
    fun neuerAnrufImSelbenSchwungErbtDieKameraNicht() = calling { anna, bob ->
        talk(anna, bob)
        bob.calls.setCamera(true)
        eventually("Bobs Kamera") { bob.voices.last().camera && bob.calls.loud.value != null }
        val first = anna.id
        val states = CopyOnWriteArrayList<CallState>()
        val watch = CoroutineScope(Dispatchers.Unconfined).launch { bob.calls.state.collect(states::add) }
        val run = bob.run!!
        run.cancelAndJoin()
        anna.calls.hangUp(first)
        eventually("Anna fertig") { anna.state is CallState.Ended }
        anna.calls.dial("bob")
        eventually("Angebot unterwegs") { (anna.state as? CallState.Calling)?.offered == true }
        delay(500)
        bob.start()
        eventually("klingelt neu") { (bob.state as? CallState.Incoming)?.let { it.id != first } == true }
        assertTrue(states.none { it is CallState.Ended || it is CallState.Idle }, "beides in einem Schwung")
        watch.cancel()
        assertFalse(bob.calls.video.value.camera)
        assertEquals(null, bob.calls.loud.value)
        bob.calls.accept(bob.id)
        eventually("sprechen") { bob.state is CallState.Active && anna.state is CallState.Active }
        delay(500)
        assertEquals(2, bob.voices.size)
        assertFalse(bob.voices.last().camera)
        assertFalse(bob.voices.first().camera && !bob.voices.first().closed)
    }

    /** Sonst zeigt die App schon „Stumm“, während der andere noch mithört. */
    @Test
    fun stummGiltAuchWaehrendDieKameraStartet() = calling { anna, bob ->
        talk(anna, bob)
        val voice = anna.voices.single()
        voice.opening = CompletableDeferred()
        anna.calls.setCamera(true)
        eventually("öffnet") { voice.camera }
        anna.calls.setMuted(true)
        eventually("stumm, obwohl die Kamera noch startet") { voice.muted }
        voice.opening!!.complete(Unit)
        eventually("Bild geht hinaus") { voice.sent?.first == true }
        assertTrue(voice.muted)
    }

    @Test
    fun zuSpaetAbgebrocheneKameraGehtWiederAus() = calling { anna, bob ->
        talk(anna, bob)
        val voice = anna.voices.single()
        val late = CompletableDeferred<Unit>().also { voice.late = it }
        anna.calls.setCamera(true)
        eventually("läuft") { voice.camera }
        anna.calls.setCamera(false)
        delay(200)
        late.complete(Unit)
        eventually("wieder aus") { !voice.camera }
    }

    @Test
    fun kameraLaesstSichBeimKlingelnNichtVormerken() = calling { anna, bob ->
        bob.calls.setScreen(visible = true, unlocked = true)
        anna.calls.dial("bob")
        eventually("klingelt") { bob.state is CallState.Incoming }
        bob.calls.setCamera(true)
        bob.calls.accept(bob.id)
        eventually("sprechen") { bob.state is CallState.Active }
        delay(200)
        assertFalse(bob.calls.video.value.camera || bob.voices.single().camera)
    }

    @Test
    fun gegenueberOhneVideoUndKameraDefekt() = calling { anna, bob ->
        talk(anna, bob)
        anna.calls.setCamera(true)
        eventually("an") { anna.voices.single().camera }
        anna.voices.single().events.cameraLost()
        eventually("gemeldet") { anna.calls.video.value.cameraFailed && !anna.voices.single().camera }
        assertTrue(anna.state is CallState.Active, "Der Ton läuft weiter")
        bob.calls.hangUp(bob.id)
        eventually("aus") { anna.state is CallState.Ended && bob.state is CallState.Ended }
        anna.calls.dial("bob")
        eventually("neu") { anna.voices.size == 2 }
        anna.voices.last().events.videoRefused()
        eventually("kein Video") { anna.calls.video.value.support == VideoView.Support.NO }
    }

    @Test
    fun stummWaehrendDesVerbindensGilt() = calling { anna, _ ->
        for (muted in listOf(true, false)) {
            anna.calls.setMuted(!muted)
            val gate = CompletableDeferred<Unit>().also { anna.gate = it }
            assertTrue(anna.calls.dial("bob"))
            val count = anna.voices.size
            eventually("öffnet") { anna.voices.size > count || anna.voices.lastOrNull()?.closed == false }
            anna.calls.setMuted(!muted)
            eventually("Ausgangslage") { anna.calls.muted.value == !muted }
            delay(200)
            anna.calls.setMuted(muted)
            eventually("Anzeige") { anna.calls.muted.value == muted }
            gate.complete(Unit)
            eventually("Mikrofon wie angezeigt ($muted)") { anna.voices.last().muted == muted }
            delay(200)
            assertEquals(muted, anna.voices.last().muted)
            anna.calls.hangUp(anna.id)
            eventually("vorbei") { anna.voices.all { it.closed } && anna.state !is CallState.Calling }
        }
    }
}
