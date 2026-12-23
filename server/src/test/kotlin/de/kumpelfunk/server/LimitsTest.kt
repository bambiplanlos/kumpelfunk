package de.kumpelfunk.server

import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.ServerFrame
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals

class LimitsTest {
    private fun message(id: String, to: TestUser) = ClientFrame.Send(id, to.name, to.accountId, 3, byteArrayOf(1))

    @Test
    fun vorgabenEntsprechenDemEntwurf() =
        assertEquals(Limits(1_000, 500L * 1024 * 1024, 1_500), Limits())

    @Test
    fun vollesPostfachWirdGemeldetUndWiederFrei() = serverTest(Limits(waitingPerRecipient = 2)) {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        repeat(2) { a.send(message("m$it", bob)); assertEquals(ServerFrame.Accepted("m$it"), a.next()) }
        a.send(message("m2", bob))
        assertEquals(ServerFrame.Rejected("m2", ErrorCodes.BUSY), a.next())
        a.send(message("m1", bob))
        assertEquals(ServerFrame.Accepted("m1"), a.next(), "Wiederholung einer angenommenen Nachricht")
        connect(bob).send(ClientFrame.Ack("anna", "m0"))
        a.next()
        a.send(message("m2", bob))
        assertEquals(ServerFrame.Accepted("m2"), a.next())
    }

    @Test
    fun zuVieleNachrichtenProMinute() = serverTest(Limits(messagesPerMinute = 5)) {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        repeat(5) { a.send(message("m$it", bob)); assertEquals(ServerFrame.Accepted("m$it"), a.next()) }
        a.send(message("m5", bob))
        assertEquals(ServerFrame.Rejected("m5", ErrorCodes.BUSY), a.next())
        clock.advance(Duration.ofMinutes(1))
        a.send(message("m5", bob))
        assertEquals(ServerFrame.Accepted("m5"), a.next())
    }

    @Test
    fun speicherFuerBilderIstJeKontoBegrenzt() = serverTest(Limits(blobBytesPerAccount = 1_000)) {
        val (anna, bob) = user("anna") to user("bob")
        suspend fun upload(user: TestUser, size: Int) =
            http.post("/v1/blobs") { bearerAuth(user.token); setBody(ByteArray(size)) }
        val id = upload(anna, 600).read<BlobResponse>().blobId
        assertEquals(413, upload(anna, 401).status.value)
        assertEquals(1, dir.resolve("blobs").toFile().list()!!.size)
        assertEquals(201, upload(bob, 1_000).status.value)
        http.delete("/v1/blobs/$id") { bearerAuth(bob.token) }
        assertEquals(201, upload(anna, 1_000).status.value)
        clock.advance(Duration.ofDays(30))
        Blobs(dir.resolve("blobs"), db, clock).cleanup()
        assertEquals(0, count("blobs"))
    }
}
