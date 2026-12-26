package de.kumpelfunk.core.call

import de.kumpelfunk.core.call.CallAction.AcceptAnswer
import de.kumpelfunk.core.call.CallAction.CloseAudio
import de.kumpelfunk.core.call.CallAction.CreateAnswer
import de.kumpelfunk.core.call.CallAction.CreateOffer
import de.kumpelfunk.core.call.CallAction.Log
import de.kumpelfunk.core.call.CallAction.Send
import de.kumpelfunk.core.call.CallSignal.Kind
import de.kumpelfunk.core.call.CallState.Active
import de.kumpelfunk.core.call.CallState.Calling
import de.kumpelfunk.core.call.CallState.Connecting
import de.kumpelfunk.core.call.CallState.Ended
import de.kumpelfunk.core.call.CallState.Idle
import de.kumpelfunk.core.call.CallState.Incoming
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertIs

class CallMachineTest {
    private var time = 1_000_000L
    private val machine = CallMachine { time }

    private fun signal(kind: Kind, id: String = "a", sdp: String? = null, reason: EndReason? = null) =
        CallSignal(id, kind, sdp = sdp, reason = reason)

    private fun offer(id: String = "a") = signal(Kind.OFFER, id, "angebot-$id")
    private fun end(reason: EndReason, id: String = "a") = signal(Kind.END, id, reason = reason)
    private fun from(peer: String, vararg signals: CallSignal, phoneBusy: Boolean = false, age: Long = 0, quiet: Boolean = false) =
        machine.on(CallEvent.Signals(signals.map { IncomingSignal(peer, it, age) }, phoneBusy, quiet))

    private fun after(millis: Long): List<CallAction> { time += millis; return machine.on(CallEvent.Tick) }

    private fun dial(id: String = "a") {
        machine.on(CallEvent.Dial("bob", id))
        machine.on(CallEvent.OfferReady(id, "angebot"))
    }

    private fun talk() {
        dial()
        from("bob", signal(Kind.ANSWER, sdp = "antwort"))
        machine.on(CallEvent.AudioConnected("a"))
        assertIs<Active>(machine.state)
    }

    @Test
    fun anrufenBisZumAuflegen() {
        assertEquals(listOf<CallAction>(CreateOffer("a")), machine.on(CallEvent.Dial("bob", "a")))
        assertEquals(Calling("bob", "a", time), machine.state)
        assertEquals(
            listOf<CallAction>(Send("bob", signal(Kind.OFFER, sdp = "angebot"))), machine.on(CallEvent.OfferReady("a", "angebot")),
        )
        assertEquals(emptyList(), from("bob", signal(Kind.RINGING)))
        assertEquals(Calling("bob", "a", time, offered = true, ringing = true), machine.state)
        assertEquals(listOf<CallAction>(AcceptAnswer("a", "antwort")), from("bob", signal(Kind.ANSWER, sdp = "antwort")))
        assertEquals(Connecting("bob", "a", true, time), machine.state)
        machine.on(CallEvent.AudioConnected("a"))
        assertEquals(Active("bob", "a", true, time), machine.state)
        time += 65_000
        assertEquals(
            listOf(CloseAudio("a"), Send("bob", end(EndReason.HANGUP)), Log("bob", "a", true, EndReason.HANGUP, 65)),
            machine.on(CallEvent.HangUp("a")),
        )
        assertEquals(Ended("bob", "a", true, EndReason.HANGUP, 65), machine.state)
        machine.on(CallEvent.Dismiss)
        assertEquals(Idle, machine.state)
    }

    @Test
    fun angerufenWerdenBisDasGegenueberAuflegt() {
        assertEquals(listOf<CallAction>(Send("bob", signal(Kind.RINGING))), from("bob", offer()))
        assertEquals(Incoming("bob", "a", time, "angebot-a"), machine.state)
        assertEquals(listOf<CallAction>(CreateAnswer("a", "angebot-a")), machine.on(CallEvent.Accept("a")))
        assertEquals(Connecting("bob", "a", false, time), machine.state)
        assertEquals(
            listOf<CallAction>(Send("bob", signal(Kind.ANSWER, sdp = "antwort"))), machine.on(CallEvent.AnswerReady("a", "antwort")),
        )
        machine.on(CallEvent.AudioConnected("a"))
        time += 3_000
        assertEquals(listOf(CloseAudio("a"), Log("bob", "a", false, EndReason.HANGUP, 3)), from("bob", end(EndReason.HANGUP)))
        assertEquals(Ended("bob", "a", false, EndReason.HANGUP, 3), machine.state)
    }

    @Test
    fun ablehnen() {
        from("bob", offer())
        assertEquals(
            listOf(Send("bob", end(EndReason.DECLINED)), Log("bob", "a", false, EndReason.DECLINED, null)), machine.on(CallEvent.HangUp("a")),
        )
        assertEquals(Idle, machine.state)
    }

    @Test
    fun abgelehntOderBesetztSiehtDerAnrufer() {
        for (reason in listOf(EndReason.DECLINED, EndReason.BUSY)) {
            dial(reason.name)
            assertEquals(
                listOf(CloseAudio(reason.name), Log("bob", reason.name, true, reason, null)), from("bob", end(reason, reason.name)),
            )
            assertEquals(reason, assertIs<Ended>(machine.state).reason)
        }
    }

    @Test
    fun niemandNimmtAb() {
        dial()
        from("bob", signal(Kind.RINGING))
        assertEquals(emptyList(), after(59_999))
        assertEquals(
            listOf(CloseAudio("a"), Send("bob", signal(Kind.END, reason = EndReason.MISSED)), Log("bob", "a", true, EndReason.MISSED, null)),
            after(1),
        )
        assertEquals(Ended("bob", "a", true, EndReason.MISSED, rang = true), machine.state)
    }

    @Test
    fun alteOderBlockierteGegenstelleHatNieGeklingelt() {
        dial()
        after(60_000)
        assertEquals(false, assertIs<Ended>(machine.state).rang)
    }

    @Test
    fun verpassterAnruf() {
        from("bob", offer())
        assertEquals(listOf<CallAction>(Log("bob", "a", false, EndReason.MISSED, null)), from("bob", end(EndReason.HANGUP)))
        assertEquals(Idle, machine.state)
        // Geht das Ende verloren, hört es trotzdem irgendwann auf zu klingeln.
        from("bob", offer("b"))
        assertEquals(listOf<CallAction>(Log("bob", "b", false, EndReason.MISSED, null)), after(60_000))
        assertEquals(Idle, machine.state)
    }

    @Test
    fun wasSchonVorbeiIstKlingeltNicht() {
        val missed = { id: String -> listOf<CallAction>(Log("bob", id, false, EndReason.MISSED, null)) }
        assertEquals(missed("a"), from("bob", offer("a"), end(EndReason.MISSED, "a")))
        assertEquals(missed("b"), from("bob", end(EndReason.HANGUP, "b"), offer("b")))
        assertEquals(missed("c"), from("bob", offer("c"), age = 90_001))
        assertEquals(emptyList(), from("bob", end(EndReason.HANGUP, "d")))
        assertEquals(missed("d"), from("bob", offer("d")))
        assertEquals(Idle, machine.state)
        from("bob", offer("e"), age = 90_000)
        assertIs<Incoming>(machine.state)
    }

    @Test
    fun derselbeAnrufKlingeltNurEinmal() {
        from("bob", offer())
        assertIs<Incoming>(machine.state)
        assertEquals(emptyList(), from("bob", offer()))
        machine.on(CallEvent.HangUp("a"))
        assertEquals(emptyList(), from("bob", offer()))
        assertEquals(Idle, machine.state)
    }

    @Test
    fun fremdeUndUnpassendeSignaleAendernNichts() {
        talk()
        val before = machine.state
        assertEquals(emptyList(), from("eva", end(EndReason.HANGUP)))
        assertEquals(emptyList(), from("bob", end(EndReason.HANGUP, "alt"), signal(Kind.ANSWER, sdp = "zweite"), signal(Kind.RINGING)))
        for (event in listOf(
            CallEvent.OfferReady("alt", "x"), CallEvent.AnswerReady("alt", "x"), CallEvent.AudioLost("alt"), CallEvent.Failed("alt"),
            CallEvent.Accept("a"), CallEvent.Dismiss, CallEvent.Dial("eva", "neu"),
        )) assertEquals(emptyList(), machine.on(event), "$event")
        assertEquals(before, machine.state)
    }

    @Test
    fun besetztFuerJedenWeiteren() {
        talk()
        val before = machine.state
        val busy = listOf(Send("eva", end(EndReason.BUSY, "b")), Log("eva", "b", false, EndReason.MISSED, null))
        assertEquals(busy, from("eva", offer("b")))
        assertEquals(before, machine.state)
        machine.on(CallEvent.HangUp("a"))
        assertEquals(
            listOf(Send("eva", end(EndReason.BUSY, "c")), Log("eva", "c", false, EndReason.MISSED, null)),
            from("eva", offer("c"), phoneBusy = true),
        )
    }

    @Test
    fun neuerAnrufDesselbenKontaktsErsetztDenAlten() {
        from("bob", offer("a"))
        assertEquals(
            listOf(Log("bob", "a", false, EndReason.MISSED, null), Send("bob", signal(Kind.RINGING, "b"))), from("bob", offer("b")),
        )
        assertEquals("b", assertIs<Incoming>(machine.state).id)
    }

    /** Beim Anrufer sieht es aus, als wäre das Handy nicht erreichbar: weder „klingelt“ noch „besetzt“. */
    @Test
    fun nichtStoerenKlingeltNichtUndVerraetNichts() {
        val missed = listOf<CallAction>(Log("bob", "a", false, EndReason.MISSED, null))
        assertEquals(missed, from("bob", offer(), quiet = true))
        assertEquals(Idle, machine.state)
        // Weder das spätere Ende noch dasselbe Angebot ohne „Nicht stören“ holen den Anruf zurück.
        assertEquals(emptyList(), from("bob", end(EndReason.MISSED), quiet = true))
        assertEquals(emptyList(), from("bob", offer()))
        // Auch wer gerade über das normale Telefon spricht, sagt nicht „besetzt“.
        assertEquals(listOf<CallAction>(Log("bob", "b", false, EndReason.MISSED, null)), from("bob", offer("b"), phoneBusy = true, quiet = true))
        // Nach einem beendeten Anruf genauso.
        dial("c")
        machine.on(CallEvent.HangUp("c"))
        val ended = machine.state
        assertEquals(listOf<CallAction>(Log("carl", "d", false, EndReason.MISSED, null)), from("carl", offer("d"), quiet = true))
        assertEquals(ended, machine.state)
    }

    @Test
    fun nichtStoerenLaesstEigenenAnruf() {
        dial()
        assertEquals(
            listOf<CallAction>(Send("carl", end(EndReason.BUSY, "c")), Log("carl", "c", false, EndReason.MISSED, null)),
            from("carl", offer("c"), quiet = true),
        )
        assertEquals(listOf<CallAction>(AcceptAnswer("a", "antwort")), from("bob", signal(Kind.ANSWER, sdp = "antwort"), quiet = true))
        assertEquals(Connecting("bob", "a", true, time), machine.state)
    }

    /** Eingeschaltet, während es schon klingelt: Auch der Zweite darf nichts merken, der erste Anruf klingelt weiter. */
    @Test
    fun nichtStoerenVerraetAuchBeimKlingelnNichts() {
        from("bob", offer())
        val ringing = machine.state
        assertIs<Incoming>(ringing)
        assertEquals(listOf<CallAction>(Log("uwe", "c", false, EndReason.MISSED, null)), from("uwe", offer("c"), quiet = true))
        assertEquals(ringing, machine.state)
        // Ohne „Nicht stören“ wie bisher.
        assertEquals(
            listOf<CallAction>(Send("eve", end(EndReason.BUSY, "d")), Log("eve", "d", false, EndReason.MISSED, null)), from("eve", offer("d")),
        )
    }

    @Test
    fun gleichzeitigWaehlenTrotzNichtStoeren() {
        dial("b")
        assertEquals(listOf(CloseAudio("b"), CreateAnswer("a", "angebot-a")), from("bob", offer("a"), quiet = true))
        assertEquals(Connecting("bob", "a", false, time), machine.state)
    }

    @Test
    fun gleichzeitigerAnrufWirdEinGespraech() {
        // Die kleinere Kennung gewinnt, auf beiden Seiten gleich.
        dial("b")
        assertEquals(listOf(CloseAudio("b"), CreateAnswer("a", "angebot-a")), from("bob", offer("a")))
        assertEquals(Connecting("bob", "a", false, time), machine.state)

        val other = CallMachine { time }
        other.on(CallEvent.Dial("anna", "a"))
        assertEquals(emptyList(), other.on(CallEvent.Signals(listOf(IncomingSignal("anna", offer("b"))))))
        other.on(CallEvent.OfferReady("a", "angebot-a"))
        assertEquals(
            listOf<CallAction>(AcceptAnswer("a", "antwort")),
            other.on(CallEvent.Signals(listOf(IncomingSignal("anna", signal(Kind.ANSWER, sdp = "antwort"))))),
        )
        assertEquals(Connecting("anna", "a", true, time), other.state)
    }

    @Test
    fun auflegenVorDemAngebotVerraetNichts() {
        machine.on(CallEvent.Dial("bob", "a"))
        assertEquals(listOf(CloseAudio("a"), Log("bob", "a", true, EndReason.HANGUP, null)), machine.on(CallEvent.HangUp("a")))
        assertEquals(emptyList(), machine.on(CallEvent.OfferReady("a", "angebot")))
    }

    @Test
    fun auflegenWaehrendEsKlingeltBeendetDasKlingeln() {
        dial()
        assertEquals(
            listOf(CloseAudio("a"), Send("bob", end(EndReason.HANGUP)), Log("bob", "a", true, EndReason.HANGUP, null)),
            machine.on(CallEvent.HangUp("a")),
        )
    }

    @Test
    fun verbindungKommtNichtZustande() {
        dial()
        from("bob", signal(Kind.ANSWER, sdp = "antwort"))
        assertEquals(emptyList(), after(29_999))
        after(1)
        assertEquals(EndReason.FAILED, assertIs<Ended>(machine.state).reason)

        machine.on(CallEvent.Dial("bob", "b"))
        assertEquals(listOf(CloseAudio("b"), Log("bob", "b", true, EndReason.FAILED, null)), machine.on(CallEvent.Failed("b")))
    }

    @Test
    fun kurzerAussetzerIstKeinEnde() {
        talk()
        machine.on(CallEvent.AudioLost("a"))
        after(10_000)
        machine.on(CallEvent.AudioLost("a"))
        assertEquals(emptyList(), after(4_999))
        machine.on(CallEvent.AudioConnected("a"))
        assertEquals(emptyList(), after(60_000))
        machine.on(CallEvent.AudioLost("a"))
        time += 15_000
        assertEquals(
            listOf(CloseAudio("a"), Send("bob", end(EndReason.FAILED)), Log("bob", "a", true, EndReason.FAILED, 89)),
            machine.on(CallEvent.Tick),
        )
    }

    @Test
    fun angebotOhneTonKlingeltNicht() {
        assertEquals(emptyList(), from("bob", signal(Kind.OFFER)))
        assertEquals(Idle, machine.state)
        dial()
        from("bob", signal(Kind.ANSWER))
        assertEquals(EndReason.FAILED, assertIs<Ended>(machine.state).reason)
    }

    @Test
    fun annehmenUndAuflegenGeltenNurFuerDenGesehenenAnruf() {
        from("bob", offer("a"))
        from("bob", end(EndReason.HANGUP, "a"))
        from("eva", offer("b"))
        assertEquals(emptyList(), machine.on(CallEvent.Accept("a")))
        assertEquals(emptyList(), machine.on(CallEvent.HangUp("a")))
        assertEquals("b", assertIs<Incoming>(machine.state).id)
    }

    @Test
    fun videoBleibtVomWaehlenBisZumEintrag() {
        machine.on(CallEvent.Dial("bob", "a", video = true))
        assertEquals(
            listOf<CallAction>(Send("bob", signal(Kind.OFFER, sdp = "angebot").copy(video = true))), machine.on(CallEvent.OfferReady("a", "angebot")),
        )
        from("bob", signal(Kind.RINGING))
        assertEquals(true, assertIs<Calling>(machine.state).video)
        from("bob", signal(Kind.ANSWER, sdp = "antwort"))
        assertEquals(true, assertIs<Connecting>(machine.state).video)
        machine.on(CallEvent.AudioConnected("a"))
        assertEquals(true, assertIs<Active>(machine.state).video)
        assertEquals(Log("bob", "a", true, EndReason.HANGUP, 0, video = true), machine.on(CallEvent.HangUp("a")).last())
        assertEquals(true, assertIs<Ended>(machine.state).video)

        from("bob", offer("b").copy(video = true))
        assertEquals(true, assertIs<Incoming>(machine.state).video)
        machine.on(CallEvent.Accept("b"))
        assertEquals(true, assertIs<Connecting>(machine.state).video)
    }

    @Test
    fun verpassterVideoanrufStehtAlsVideoImChat() {
        assertEquals(
            listOf<CallAction>(Log("bob", "a", false, EndReason.MISSED, null, video = true)), from("bob", offer("a").copy(video = true), age = 90_001),
        )
        from("bob", offer("b").copy(video = true))
        assertEquals(listOf<CallAction>(Log("bob", "b", false, EndReason.MISSED, null, video = true)), from("bob", end(EndReason.HANGUP, "b")))
    }

    @Test
    fun ohneFeldIstEsEinSprachanruf() {
        from("bob", offer())
        assertEquals(false, assertIs<Incoming>(machine.state).video)
    }

    @Test
    fun gleichzeitigMitUndOhneVideoWirdVideo() {
        for ((annasVideo, bobsVideo) in listOf(true to false, false to true, true to true, false to false)) {
            // Annas Kennung ist die kleinere, ihr Anruf bleibt.
            val anna = CallMachine { time }
            val bob = CallMachine { time }
            anna.on(CallEvent.Dial("bob", "a", annasVideo))
            bob.on(CallEvent.Dial("anna", "b", bobsVideo))
            val annasOffer = anna.on(CallEvent.OfferReady("a", "x")).filterIsInstance<Send>().single().signal
            val bobsOffer = bob.on(CallEvent.OfferReady("b", "y")).filterIsInstance<Send>().single().signal
            anna.on(CallEvent.Signals(listOf(IncomingSignal("bob", bobsOffer))))
            bob.on(CallEvent.Signals(listOf(IncomingSignal("anna", annasOffer))))
            for (state in listOf(anna.state, bob.state)) {
                assertEquals("a", assertIs<CallState.Call>(state).id)
                assertEquals(annasVideo || bobsVideo, state.video, "$annasVideo $bobsVideo $state")
            }
        }
    }

    /** Die Kennung wählt der Anrufer. Zwei Kontakte können sich absprechen und dieselbe nehmen. */
    @Test
    fun neuerAnrufIstAuchMitBekannterKennungNeu() {
        val active = CallState.Active("anna", "x", false, 0)
        assertTrue(isNewCall(active, CallState.Incoming("carl", "x", 0, "sdp")), "anderer Kontakt")
        assertTrue(isNewCall(active, CallState.Incoming("anna", "x", 0, "sdp")), "klingelt wieder")
        assertTrue(isNewCall(CallState.Ended("anna", "x", true, EndReason.HANGUP), CallState.Incoming("anna", "x", 0, "sdp")), "ruft zurück")
        assertTrue(isNewCall(CallState.Calling("anna", "x", 0), CallState.Incoming("carl", "x", 0, "sdp")))
        assertTrue(isNewCall(CallState.Incoming("anna", "x", 0, "sdp"), CallState.Incoming("carl", "x", 0, "sdp")))
        assertTrue(isNewCall(CallState.Idle, CallState.Calling("anna", "y", 0)))
    }

    /** Sonst gingen Stumm und Kamera mitten im Gespräch verloren. */
    @Test
    fun derselbeAnrufBleibtDerselbe() {
        val calling = CallState.Calling("anna", "x", 0)
        val incoming = CallState.Incoming("anna", "x", 0, "sdp")
        val connecting = CallState.Connecting("anna", "x", true, 0)
        val active = CallState.Active("anna", "x", true, 0)
        for ((before, now) in listOf(
            calling to calling.copy(ringing = true), calling to connecting, calling to connecting.copy(id = "a", outgoing = false),
            incoming to incoming, incoming to connecting, connecting to active, active to active.copy(lostAt = 5),
            active to CallState.Ended("anna", "x", true, EndReason.HANGUP), CallState.Ended("anna", "x", true, EndReason.HANGUP) to CallState.Idle,
        )) assertFalse(isNewCall(before, now), "$before -> $now")
    }
}
