package de.kumpelfunk.server

import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.ReceiptKind
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SessionResponse
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClipServerTest {
    private val week = Duration.ofDays(7)

    private suspend fun ServerTest.upload(size: Int, token: String, kind: String = "?clip=1") =
        http.post("/v1/blobs$kind") { bearerAuth(token); setBody(ByteArray(size)) }

    private suspend fun ServerTest.id(size: Int, token: String, kind: String = "?clip=1") = upload(size, token, kind).read<BlobResponse>().blobId
    private suspend fun ServerTest.status(id: String, token: String) = http.get("/v1/blobs/$id") { bearerAuth(token) }.status.value
    private suspend fun ServerTest.remove(id: String, token: String) = http.delete("/v1/blobs/$id") { bearerAuth(token) }.status.value
    private suspend fun ServerTest.again(user: TestUser) = user.also { it.token = login(it, nonce(it.name)).read<SessionResponse>().token }
    private fun clip(id: String, to: TestUser) =
        ClientFrame.Send(id, to.name, to.accountId, 3, byteArrayOf(1), quiet = true, moment = true, clip = true)

    @Test
    fun dateiBleibtSiebenTage() = serverTest {
        val anna = user("anna")
        val clip = id(10, anna.token)
        val moment = id(10, anna.token, "?moment=1")
        val blobs = Blobs(dir.resolve("blobs"), db, clock)
        clock.advance(Duration.ofHours(25))
        again(anna)
        blobs.cleanupMoments()
        assertEquals(200, status(clip, anna.token))
        assertEquals(404, status(moment, anna.token), "ein Moment bleibt bei 24 Stunden")
        clock.advance(week.minusHours(25))
        again(anna)
        assertEquals(404, status(clip, anna.token), "schon vor dem Aufräumen")
        assertEquals(1, count("blobs"))
        blobs.cleanupMoments()
        assertEquals(0, count("blobs"))
    }

    @Test
    fun umschlagBleibtSiebenTage() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        val carla = user("carla")
        connect(anna).apply {
            send(clip("c1", bob)); send(clip("c2", carla))
            next(); next()
            close()
        }
        clock.advance(Duration.ofDays(6))
        cleanupMoments(db, clock.instant())
        connect(again(bob)).apply {
            assertEquals("c1", (next() as ServerFrame.Deliver).id)
            send(ClientFrame.Ack("anna", "c1"))
            assertSilent()
        }
        clock.advance(Duration.ofDays(1))
        connect(again(carla)).assertSilent()
        cleanupMoments(db, clock.instant())
        assertEquals(0, db.tx { query("SELECT count(*) FROM envelopes WHERE id = 'c2'") { it.getInt(1) } }.single())
        val socket = connect(again(anna))
        assertEquals(setOf<ServerFrame>(ServerFrame.Receipt("c1", ReceiptKind.DELIVERED), ServerFrame.Receipt("c2", ReceiptKind.EXPIRED)), setOf(socket.next(), socket.next()))
    }

    @Test
    fun nurDerBesitzerLoescht() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        val id = id(10, anna.token)
        assertEquals(403, remove(id, bob.token))
        assertEquals(204, remove(id, anna.token))
    }

    /** Ein zurückgespielter alter Server löscht ihn dann nach 24 Stunden statt nach 30 Tagen. */
    @Test
    fun zaehltFuerAlteServerAlsMoment() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        id(10, anna.token)
        connect(anna).apply { send(ClientFrame.Send("c", "bob", bob.accountId, 3, byteArrayOf(1), clip = true)); next() }
        for (table in listOf("blobs", "envelopes")) assertEquals(listOf(1 to 1), db.tx { query("SELECT moment, clip FROM $table") { it.getInt(1) to it.getInt(2) } })
    }

    @Test
    fun grenzenZaehlenGetrennt() = serverTest(Limits(blobBytesPerAccount = 100, momentBytesPerAccount = 50, clipBytesPerAccount = 70)) {
        val anna = user("anna")
        assertEquals(201, upload(70, anna.token).status.value)
        assertEquals(413, upload(1, anna.token).status.value)
        assertEquals(201, upload(50, anna.token, "?moment=1").status.value)
        assertEquals(413, upload(1, anna.token, "?moment=1").status.value)
        assertEquals(201, upload(100, anna.token, "").status.value)
    }

    @Test
    fun clipHoechstensAchtMegabyte() = serverTest {
        val anna = user("anna")
        val most = 8 * 1024 * 1024 + 28
        assertEquals(201, upload(most, anna.token).status.value)
        assertEquals(413, upload(9 * 1024 * 1024, anna.token).status.value)
        assertEquals(201, upload(9 * 1024 * 1024, anna.token, "?moment=1").status.value)
    }

    @Test
    fun vollerClipSpeicherLaesstAllesAndereDurch() = serverTest(Limits(clipBytesTotal = 100)) {
        val anna = user("anna")
        val bob = user("bob")
        val first = id(60, anna.token)
        val full = upload(41, bob.token)
        assertEquals(413, full.status.value)
        assertTrue(ErrorCodes.CLIPS_FULL in full.bodyAsText())
        assertEquals(201, upload(41, bob.token, "?moment=1").status.value)
        assertEquals(201, upload(41, bob.token, "").status.value)
        remove(first, anna.token)
        assertEquals(201, upload(41, bob.token).status.value)
    }

    @Test
    fun wartendeClipsSperrenKeineNachricht() = serverTest(
        Limits(waitingPerRecipient = 2, waitingPerSender = 2, waitingClipsPerRecipient = 3, waitingClipsPerSender = 2),
    ) {
        val anna = user("anna")
        val bob = user("bob")
        val carla = user("carla")
        val socket = connect(anna)
        suspend fun answer(frame: ClientFrame.Send): ServerFrame { socket.send(frame); return socket.next() }
        assertEquals(ServerFrame.Accepted("c1"), answer(clip("c1", bob)))
        assertEquals(ServerFrame.Accepted("c2"), answer(clip("c2", bob)))
        assertEquals(ServerFrame.Rejected("c3", ErrorCodes.BUSY), answer(clip("c3", bob)))
        for (id in listOf("m1", "m2")) assertEquals(ServerFrame.Accepted(id), answer(ClientFrame.Send(id, "bob", bob.accountId, 3, byteArrayOf(1))))
        assertEquals(ServerFrame.Rejected("m3", ErrorCodes.BUSY), answer(ClientFrame.Send("m3", "bob", bob.accountId, 3, byteArrayOf(1))))
        val other = connect(carla)
        other.send(clip("d1", bob)); assertEquals(ServerFrame.Accepted("d1"), other.next())
        other.send(clip("d2", bob)); assertEquals(ServerFrame.Rejected("d2", ErrorCodes.BUSY), other.next())
    }

    @Test
    fun umzugLoeschtNurClipDateien() = serverTest {
        val anna = user("anna")
        val clip = id(10, anna.token)
        val moment = id(10, anna.token, "?moment=1")
        val normal = id(10, anna.token, "")
        val blobs = Blobs(dir.resolve("blobs"), db, clock)
        blobs.deleteClips("andere")
        assertEquals(200, status(clip, anna.token))
        blobs.deleteClips(anna.accountId)
        assertEquals(listOf(404, 200, 200), listOf(clip, moment, normal).map { status(it, anna.token) })
    }

    @Test
    fun serverSagtDassErClipsKennt() = serverTest {
        val anna = user("anna")
        assertTrue((connect(anna).nextRaw() as ServerFrame.Drained).clips)
    }
}
