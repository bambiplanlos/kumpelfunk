package de.kumpelfunk.server

import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ReceiptKind
import de.kumpelfunk.core.wire.ServerFrame
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertIs

class BlockTest {
    private fun message(id: String, to: TestUser) = ClientFrame.Send(id, to.name, to.accountId, 3, byteArrayOf(1))
    private suspend fun ServerTest.block(user: TestUser, name: String) =
        http.put("/v1/blocks/$name") { bearerAuth(user.token) }.status.value
    private suspend fun ServerTest.unblock(user: TestUser, name: String) =
        http.delete("/v1/blocks/$name") { bearerAuth(user.token) }.status.value

    @Test
    fun blockierterMerktNichtsUndKommtNichtDurch() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        a.send(message("alt", bob)); a.next()
        assertEquals(204, block(bob, "anna"))
        assertEquals(0, count("envelopes"), "wartende Nachrichten verschwinden")
        a.send(message("neu", bob))
        assertEquals(ServerFrame.Accepted("neu"), a.next())
        val b = connect(bob)
        b.assertSilent()
        clock.advance(Duration.ofDays(31))
        cleanup(db, clock.instant())
        assertEquals(0, count("receipts"), "auch später kein Hinweis")

        bob.token = login(bob, nonce("bob")).read<de.kumpelfunk.core.wire.SessionResponse>().token
        assertEquals(204, unblock(bob, "anna"))
        a.send(message("danach", bob))
        a.next()
        assertEquals("danach", assertIs<ServerFrame.Deliver>(b.next()).id)
    }

    @Test
    fun blockierenGiltNurInEineRichtungUndNurFuerEinen() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val eve = user("eve")
        block(bob, "anna")
        val a = connect(anna)
        connect(bob).apply { send(message("m1", anna)); next() }
        assertEquals("m1", assertIs<ServerFrame.Deliver>(a.next()).id)
        connect(eve).apply { send(message("m2", bob)); next() }
        assertEquals(2, count("envelopes"))
    }

    @Test
    fun unbekannteUndFehlendeAnmeldung() = serverTest {
        val anna = user("anna")
        assertEquals(404, block(anna, "niemand"))
        assertEquals(204, unblock(anna, "niemand"))
        assertEquals(401, http.put("/v1/blocks/anna").status.value)
        assertEquals(401, http.delete("/v1/account").status.value)
    }

    @Test
    fun kontoLoeschenHinterlaesstNichts() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val (a, b) = connect(anna) to connect(bob)
        block(anna, "bob"); unblock(anna, "bob"); block(anna, "bob")
        http.post("/v1/blobs") { bearerAuth(anna.token); setBody(byteArrayOf(1)) }
        b.close()
        a.send(message("von-anna", bob)); a.next()
        val b2 = connect(bob)
        assertIs<ServerFrame.Deliver>(b2.next())
        unblock(anna, "bob")
        a.close()
        b2.send(message("an-anna", anna)); b2.next()

        assertEquals(204, http.delete("/v1/account") { bearerAuth(anna.token) }.status.value)
        assertEquals(ServerFrame.Receipt("an-anna", ReceiptKind.EXPIRED), b2.next())
        assertEquals(0, count("envelopes"))
        assertEquals(0, count("blobs"))
        assertEquals(0, count("blocks"))
        assertEquals(1, count("accounts"))
        assertEquals(0, dir.resolve("blobs").toFile().list()!!.size)
        assertEquals(401, keys("bob", anna.token).status.value)
    }

    @Test
    fun nachrichtenEinesGesperrtenKontosKommenNochAn() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        connect(anna).apply { send(message("m1", bob)); next(); close() }
        Accounts(db, clock, NameHash.load(dir)).revoke("anna")
        val b = connect(bob)
        assertEquals("anna", assertIs<ServerFrame.Deliver>(b.next()).from)
        b.send(ClientFrame.Ack("anna", "m1"))
        b.assertSilent()
        assertEquals(0, count("envelopes"))
        assertEquals(0, count("receipts"))
    }
}
