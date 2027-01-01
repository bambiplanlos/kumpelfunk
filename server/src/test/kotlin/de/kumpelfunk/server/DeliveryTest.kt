package de.kumpelfunk.server

import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.ReceiptKind
import de.kumpelfunk.core.wire.ServerFrame
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class DeliveryTest {
    private fun message(id: String, to: TestUser, body: ByteArray = id.toByteArray(), account: String = to.accountId) =
        ClientFrame.Send(id, to.name, account, 3, body)

    private suspend fun TestSocket.nextDeliver() = assertIs<ServerFrame.Deliver>(next())

    @Test
    fun endeDerSchlangeKommtNachAllenNachrichten() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        connect(anna).apply { repeat(60) { send(message("m$it", bob)); next() }; close() }
        val b = connect(bob)
        val frames = List(61) { b.nextRaw() }
        assertEquals(60, frames.take(60).count { it is ServerFrame.Deliver })
        assertEquals(ServerFrame.Drained(pushRegistered = false, slips = true, moments = true, clips = true), frames.last())
    }

    @Test
    fun zustellungOnlineMitQuittung() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val (a, b) = connect(anna) to connect(bob)
        a.send(message("m1", bob, byteArrayOf(0, -1, 7)))
        assertEquals(ServerFrame.Accepted("m1"), a.next())
        val deliver = b.nextDeliver()
        assertEquals(listOf("m1", "anna", anna.accountId, 3), listOf(deliver.id, deliver.from, deliver.fromAccountId, deliver.type))
        assertContentEquals(byteArrayOf(0, -1, 7), deliver.body)
        b.send(ClientFrame.Ack("anna", "m1"))
        assertEquals(ServerFrame.Receipt("m1", ReceiptKind.DELIVERED), a.next())
        assertEquals(0, count("envelopes"))
        a.send(ClientFrame.ReceiptAck("m1"))
        a.send(message("m2", bob))
        a.next()
        assertEquals(0, count("receipts"))
    }

    @Test
    fun spaeterVerbundenBekommtAllesInReihenfolge() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        val ids = List(120) { "m$it" }
        for (id in ids) { a.send(message(id, bob)); a.next() }
        val b = connect(bob)
        assertEquals(ids, List(120) { b.nextDeliver().id })
    }

    @Test
    fun ohneBestaetigungErneuteZustellung() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        a.send(message("m1", bob)); a.next()
        connect(bob).apply { assertEquals("m1", nextDeliver().id); close() }
        val again = connect(bob)
        assertEquals("m1", again.nextDeliver().id)
        again.send(ClientFrame.Ack("anna", "m1"))
        a.next()
        again.close()
        connect(bob).assertSilent()
    }

    @Test
    fun doppeltGesendetWirdEinmalZugestellt() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val (a, b) = connect(anna) to connect(bob)
        repeat(2) { a.send(message("m1", bob)); assertEquals(ServerFrame.Accepted("m1"), a.next()) }
        b.nextDeliver()
        b.assertSilent()
        b.send(ClientFrame.Ack("anna", "m1"))
        a.next()
        a.send(message("m1", bob))
        assertEquals(ServerFrame.Accepted("m1"), a.next())
        b.assertSilent()
    }

    @Test
    fun fehlerWerdenGemeldet() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        a.send(message("m1", bob, account = "alt"))
        assertEquals(ServerFrame.Rejected("m1", ErrorCodes.ACCOUNT_CHANGED), a.next())
        a.send(message("m2", TestUser("niemand")))
        assertEquals(ServerFrame.Rejected("m2", ErrorCodes.UNKNOWN_USER), a.next())
        a.send(message("m3", bob, ByteArray(64 * 1024 + 1)))
        assertEquals(ServerFrame.Rejected("m3", ErrorCodes.TOO_LARGE), a.next())
        a.send(message("m4", bob, ByteArray(64 * 1024)))
        assertEquals(ServerFrame.Accepted("m4"), a.next())
        assertEquals(1, count("envelopes"))
    }

    @Test
    fun quittungErreichtSpaeterVerbundenenAbsender() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        connect(anna).apply { send(message("m1", bob)); next(); close() }
        val b = connect(bob)
        b.nextDeliver()
        b.send(ClientFrame.Ack("anna", "m1"))
        assertEquals(ServerFrame.Receipt("m1", ReceiptKind.DELIVERED), connect(anna).next())
    }

    @Test
    fun fremdeBestaetigungLoeschtNichts() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val eve = connect(user("eve"))
        val a = connect(anna)
        a.send(message("m1", bob)); a.next()
        eve.send(ClientFrame.Ack("anna", "m1"))
        eve.assertSilent()
        assertEquals(1, count("envelopes"))
    }

    @Test
    fun neueVerbindungErsetztAlte() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val old = connect(bob)
        // connect() kehrt schon nach dem Handschlag zurück. Erst die Antwort zeigt, dass der Server soweit ist.
        old.send(message("x", TestUser("niemand")))
        old.next()
        val new = connect(bob)
        old.awaitClosed()
        val a = connect(anna)
        a.send(message("m1", bob)); a.next()
        assertEquals("m1", new.nextDeliver().id)
    }

    @Test
    fun wenigeEinmalschluesselWerdenGemeldet() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val b = connect(bob)
        repeat(81) {
            if (it % 25 == 0) clock.advance(Duration.ofMinutes(1))
            keys("bob", anna.token)
        }
        assertEquals(ServerFrame.KeysLow(19), b.next())
        b.close()
        assertEquals(ServerFrame.KeysLow(19), connect(bob).next())
    }

    @Test
    fun gesperrtesKontoWirdGetrenntUndAbsenderErfaehrtEs() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        a.send(message("m1", bob)); a.next()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        a.close()
        assertEquals(ServerFrame.Receipt("m1", ReceiptKind.EXPIRED), connect(anna).next())

        val again = connect(anna)
        again.next()
        Accounts(db, clock, NameHash.load(dir)).revoke("anna")
        again.send(ClientFrame.ReceiptAck("x"))
        again.awaitClosed()
    }

    @Test
    fun kaputterFrameTrenntNurDieseVerbindung() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        a.session.send(io.ktor.websocket.Frame.Text("{kaputt"))
        a.awaitClosed()
        val again = connect(anna)
        again.send(message("m1", bob))
        assertEquals(ServerFrame.Accepted("m1"), again.next())
    }
}
