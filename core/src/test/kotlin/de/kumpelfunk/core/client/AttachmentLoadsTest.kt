package de.kumpelfunk.core.client

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class AttachmentLoadsTest {
    private val app = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val present = MutableStateFlow(true)
    private val started = AtomicInteger()
    private val broken = AtomicInteger()
    @Volatile private var begun = CompletableDeferred<Unit>()
    @Volatile private var file = CompletableDeferred<ByteArray>()

    /** Ob ein Laden ohne Antippen erlaubt ist, wie die App es fragt und wie das Handy einen Wechsel meldet. */
    @Volatile private var allowed = true
    private val network = MutableStateFlow(true)

    /** Offen heißt: Kein anderes Laden ist mehr vorher dran. */
    @Volatile private var turn = CompletableDeferred(Unit)
    private val order = CopyOnWriteArrayList<String>()
    private val queued = AtomicInteger()

    private val loads = AttachmentLoads(app, { present }, { allowed }, network) { message, beforeStart ->
        queued.incrementAndGet()
        turn.await()
        beforeStart()
        order += message.id
        started.incrementAndGet()
        begun.complete(Unit)
        try {
            file.await()
        } catch (e: CancellationException) {
            broken.incrementAndGet()
            throw e
        }
    }

    private val video = Content.Video("blob", ByteArray(32), ByteArray(32), 1, 1, 1, 1, ByteArray(1))
    private fun message(id: String = "1", chat: String = "bob", content: Content? = null) =
        StoredMessage(id, chat, false, content, MessageState.RECEIVED, 1, read = true)

    /** Beim Schließen bricht der App-Bereich ab, was ein gescheiterter Test noch offen ließ. */
    @AfterEach
    fun after() = app.cancel()

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(5_000) { supervisorScope(block) } }

    @Test
    fun werGehtBrichtDasLadenNichtAbUndFindetEsWieder() = test {
        val first = async { loads.load(message()) }
        begun.await()
        first.cancelAndJoin()
        // Sofort begonnen, sonst wäre das Laden vielleicht schon fertig, bevor jemand wiederkommt.
        val second = async(start = CoroutineStart.UNDISPATCHED) { loads.load(message()) }
        file.complete(byteArrayOf(1, 2))
        assertContentEquals(byteArrayOf(1, 2), second.await())
        assertEquals(1 to 0, started.get() to broken.get(), "einmal begonnen, nie abgebrochen")
    }

    @Test
    fun mehrereWartenAufDasselbeLaden() = test {
        val all = List(3) { async { loads.load(message()) } }
        val other = async { loads.load(message(chat = "uwe", content = video)) }
        begun.await()
        while (started.get() < 2) delay(5)
        delay(100)
        file.complete(byteArrayOf(3))
        for (one in all + other) assertContentEquals(byteArrayOf(3), one.await())
        assertEquals(2, started.get(), "je Anhang einmal")
    }

    @Test
    fun mitDerNachrichtEndetAuchDasLaden() = test {
        val waiting = async { loads.load(message()) }
        begun.await()
        present.value = false
        assertFailsWith<AttachmentUnavailableException> { waiting.await() }
        assertEquals(1, broken.get())
    }

    /** Beim Löschen des Kontos. Danach fängt ein neues Laden wieder von vorn an. */
    @Test
    fun anhaltenBeendetAlles() = test {
        val waiting = async { loads.load(message()) }
        begun.await()
        loads.stop()
        assertFailsWith<AttachmentUnavailableException> { waiting.await() }
        begun = CompletableDeferred()
        val again = async { loads.load(message()) }
        begun.await()
        file.complete(byteArrayOf(4))
        assertContentEquals(byteArrayOf(4), again.await())
        assertEquals(2 to 1, started.get() to broken.get())
    }

    @Test
    fun nachEinemFehlerGehtEsNeuLos() = test {
        file.completeExceptionally(IOException("weg"))
        assertFailsWith<IOException> { loads.load(message()) }
        file = CompletableDeferred(byteArrayOf(5))
        assertContentEquals(byteArrayOf(5), loads.load(message()))
        assertTrue(started.get() == 2)
    }

    /** Im WLAN von selbst begonnen, dann nur noch Mobilfunk. */
    @Test
    fun ungefragtesLadenEndetMitDemWlan() = test {
        val waiting = async { loads.load(message(), LoadReason.UNASKED) }
        begun.await()
        network.value = false
        assertFailsWith<AttachmentUnavailableException> { waiting.await() }
        assertEquals(1, broken.get())
    }

    @Test
    fun angetipptesLaedtUeberMobilfunkWeiter() = test {
        val waiting = async { loads.load(message()) }
        begun.await()
        allowed = false
        network.value = false
        delay(100)
        file.complete(byteArrayOf(6))
        assertContentEquals(byteArrayOf(6), waiting.await())
        assertEquals(1 to 0, started.get() to broken.get())
    }

    /** Wer ein von selbst begonnenes Video antippt, will es auch sehen. */
    @Test
    fun antippenMachtAusUngefragtemGewolltes() = test {
        val unasked = async { loads.load(message(), LoadReason.UNASKED) }
        begun.await()
        val tapped = async { loads.load(message()) }
        delay(100)
        allowed = false
        network.value = false
        delay(100)
        file.complete(byteArrayOf(7))
        for (one in listOf(unasked, tapped)) assertContentEquals(byteArrayOf(7), one.await())
        assertEquals(1 to 0, started.get() to broken.get())
    }

    /** Noch bevor das Handy den Wechsel meldet: Gefragt wird, wenn das Warten vorbei ist. */
    @Test
    fun wartendesFragtVorDemBeginnNochEinmal() = test {
        turn = CompletableDeferred()
        val unasked = async { loads.load(message("1"), LoadReason.UNASKED) }
        while (queued.get() < 1) delay(5)
        val tapped = async { loads.load(message("2")) }
        delay(100)
        allowed = false
        file.complete(byteArrayOf(8))
        turn.complete(Unit)
        assertFailsWith<AttachmentUnavailableException> { unasked.await() }
        assertContentEquals(byteArrayOf(8), tapped.await())
        assertEquals(1, started.get())
    }

    @Test
    fun ungefragtesBeginntUeberMobilfunkGarNicht() = test {
        allowed = false
        assertFailsWith<AttachmentUnavailableException> { loads.load(message(), LoadReason.UNASKED) }
        assertEquals(0, queued.get())
    }

    /** Das alte Laden räumt noch auf, da tippt jemand: Er bekommt ein neues und keinen Fehler. */
    @Test
    fun antippenBeimAnhaltenBeginntNeu() = test {
        val cleaning = CompletableDeferred<Unit>()
        val stopping = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val slow = AttachmentLoads(app, { present }, { allowed }, network) { _, _ ->
            if (calls.incrementAndGet() > 1) return@AttachmentLoads byteArrayOf(9)
            begun.complete(Unit)
            try {
                file.await()
            } finally {
                stopping.complete(Unit)
                withContext(NonCancellable) { cleaning.await() }
            }
        }
        val unasked = async { slow.load(message(), LoadReason.UNASKED) }
        begun.await()
        network.value = false
        stopping.await()
        val tapped = async { slow.load(message()) }
        delay(100)
        cleaning.complete(Unit)
        assertContentEquals(byteArrayOf(9), tapped.await())
        assertFailsWith<AttachmentUnavailableException> { unasked.await() }
    }

    /** Schnell durch den Chat geblättert: Was noch wartet und niemand mehr sieht, kostet weder Zeit noch Datenvolumen. */
    @Test
    fun vorbeigeblaettertesFaelltAusDerSchlange() = test {
        for (reason in listOf(LoadReason.SEEN, LoadReason.UNASKED)) {
            order.clear(); begun = CompletableDeferred(); file = CompletableDeferred()
            val first = async { loads.load(message("1"), reason) }
            begun.await()
            val passed = async { loads.load(message("2"), reason) }
            val stays = async { loads.load(message("3"), reason) }
            delay(100)
            passed.cancelAndJoin()
            file.complete(byteArrayOf(1))
            for (one in listOf(first, stays)) assertContentEquals(byteArrayOf(1), one.await())
            delay(100)
            assertEquals(listOf("1", "3"), order.toList())
        }
    }

    /** Solange noch jemand darauf wartet, bleibt es in der Schlange. */
    @Test
    fun einerVonZweiWartendenGeht() = test {
        val first = async { loads.load(message("1"), LoadReason.SEEN) }
        begun.await()
        val both = List(2) { async { loads.load(message("2"), LoadReason.SEEN) } }
        delay(100)
        both[0].cancelAndJoin()
        file.complete(byteArrayOf(1))
        assertContentEquals(byteArrayOf(1), first.await())
        assertContentEquals(byteArrayOf(1), both[1].await())
    }

    @Test
    fun begonnenesLaedtAuchVorbeigeblaettertZuEnde() = test {
        val first = async { loads.load(message("1"), LoadReason.SEEN) }
        begun.await()
        first.cancelAndJoin()
        val again = async(start = CoroutineStart.UNDISPATCHED) { loads.load(message("1"), LoadReason.SEEN) }
        file.complete(byteArrayOf(1))
        assertContentEquals(byteArrayOf(1), again.await())
        assertEquals(listOf("1") to 0, order.toList() to broken.get())
    }

    /** 4 wird gleich angetippt, 3 erst, als es schon wartet. */
    @Test
    fun angetipptesKommtZuerst() = test {
        val all = mutableListOf(async { loads.load(message("1"), LoadReason.UNASKED) })
        begun.await()
        for (id in listOf("2", "3")) all += async { loads.load(message(id), LoadReason.UNASKED) }
        delay(100)
        all += async { loads.load(message("4")) }
        delay(100)
        all += async { loads.load(message("3")) }
        delay(100)
        file.complete(byteArrayOf(1))
        for (one in all) assertContentEquals(byteArrayOf(1), one.await())
        assertEquals("1", order.first())
        assertEquals("2", order.last())
        assertEquals(setOf("3", "4"), order.subList(1, 3).toSet())
    }

    @Test
    fun angetipptesBleibtInDerSchlange() = test {
        val first = async { loads.load(message("1"), LoadReason.SEEN) }
        begun.await()
        val tapped = async { loads.load(message("2")) }
        delay(100)
        tapped.cancelAndJoin()
        file.complete(byteArrayOf(1))
        assertContentEquals(byteArrayOf(1), first.await())
        while (order.size < 2) delay(5)
        assertEquals(listOf("1", "2"), order.toList())
    }

    /** Für Bilder gibt es keine Regel zum Mobilfunk. */
    @Test
    fun gezeigtesLaedtAuchUeberMobilfunk() = test {
        allowed = false
        network.value = false
        file.complete(byteArrayOf(1))
        assertContentEquals(byteArrayOf(1), loads.load(message(), LoadReason.SEEN))
    }

    /** Ein großes Video hält keine Bilder und Sprachnachrichten auf. */
    @Test
    fun videosHabenIhreEigeneSchlange() = test {
        val both = listOf(message("1", content = video), message("2")).map { async { loads.load(it) } }
        while (started.get() < 2) delay(5)
        file.complete(byteArrayOf(1))
        for (one in both) assertContentEquals(byteArrayOf(1), one.await())
    }
}
