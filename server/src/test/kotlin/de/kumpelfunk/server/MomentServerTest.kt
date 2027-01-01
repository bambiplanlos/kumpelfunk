package de.kumpelfunk.server

import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ReceiptKind
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SessionResponse
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.sql.DriverManager
import java.time.Duration
import kotlin.io.path.listDirectoryEntries
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MomentServerTest {
    private val day = Duration.ofHours(24)

    private suspend fun ServerTest.upload(size: Int, token: String, moment: Boolean = true): HttpResponse =
        http.post("/v1/blobs" + if (moment) "?moment=1" else "") { bearerAuth(token); setBody(ByteArray(size)) }

    private suspend fun ServerTest.id(size: Int, token: String, moment: Boolean = true) =
        upload(size, token, moment).read<BlobResponse>().blobId

    private suspend fun ServerTest.status(id: String, token: String) = http.get("/v1/blobs/$id") { bearerAuth(token) }.status.value
    private suspend fun ServerTest.remove(id: String, token: String) = http.delete("/v1/blobs/$id") { bearerAuth(token) }.status.value
    private fun ServerTest.files() = dir.resolve("blobs").listDirectoryEntries().size
    private suspend fun ServerTest.again(user: TestUser) = user.also { it.token = login(it, nonce(it.name)).read<SessionResponse>().token }

    @Test
    fun nurDerBesitzerLoeschtSeineMomentDatei() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        val id = id(10, anna.token)
        assertEquals(403, remove(id, bob.token))
        assertEquals(200, status(id, bob.token))
        assertEquals(204, remove(id, anna.token))
        assertEquals(404, status(id, bob.token))
        assertEquals(0, count("blobs"))
    }

    /** Im Einzelchat räumt weiterhin der Empfänger auf. */
    @Test
    fun normaleDateienBleibenWieBisher() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        assertEquals(204, remove(id(10, anna.token, moment = false), bob.token))
        assertEquals(204, remove("a".repeat(43), bob.token))
    }

    @Test
    fun gescheiterterUploadZaehltNichtFuerImmer() = serverTest {
        val anna = user("anna")
        val whole = id(10, anna.token)
        val running = id(10, anna.token)
        val broken = id(10, anna.token)
        val folder = dir.resolve("blobs")
        Files.delete(folder.resolve(broken))
        Files.move(folder.resolve(running), folder.resolve("$running.part"))
        Blobs(folder, db, clock).cleanupMoments()
        assertEquals(2, count("blobs"), "nur der gescheiterte ist weg")
        assertEquals(200, status(whole, anna.token))
    }

    @Test
    fun dateiIstNach24StundenGesperrtUndWirdGeraeumt() = serverTest {
        val anna = user("anna")
        val moment = id(10, anna.token)
        val normal = id(10, anna.token, moment = false)
        clock.advance(day.minusSeconds(1))
        again(anna)
        assertEquals(200, status(moment, anna.token))
        clock.advance(Duration.ofSeconds(1))
        assertEquals(404, status(moment, anna.token), "schon vor dem Aufräumen")
        assertEquals(200, status(normal, anna.token))
        val blobs = Blobs(dir.resolve("blobs"), db, clock)
        blobs.cleanupMoments()
        assertEquals(1, files())
        assertEquals(1, count("blobs"))
    }

    @Test
    fun eigeneGrenzeFuerMomente() {
        serverTest(Limits(blobBytesPerAccount = 100, momentBytesPerAccount = 50)) {
            val anna = user("anna")
            assertEquals(201, upload(50, anna.token).status.value)
            assertEquals(413, upload(1, anna.token).status.value)
            assertEquals(201, upload(100, anna.token, moment = false).status.value, "Momente zählen dort nicht mit")
            assertEquals(413, upload(1, anna.token, moment = false).status.value)
        }
    }

    @Test
    fun umschlagIstNach24StundenWeg() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        connect(anna).apply {
            send(ClientFrame.Send("m1", "bob", bob.accountId, 3, byteArrayOf(1), quiet = true, moment = true))
            send(ClientFrame.Send("m2", "bob", bob.accountId, 3, byteArrayOf(2)))
            next(); next()
            close()
        }
        clock.advance(day)
        val socket = connect(again(bob))
        assertEquals("m2", (socket.next() as ServerFrame.Deliver).id, "Abgelaufenes kommt nicht mehr an")
        socket.assertSilent()
        cleanupMoments(db, clock.instant())
        assertEquals(1, count("envelopes"))
        assertEquals(ServerFrame.Receipt("m1", ReceiptKind.EXPIRED), connect(again(anna)).next())
    }

    @Test
    fun serverSagtDassErMomenteKennt() = serverTest {
        val anna = user("anna")
        assertTrue((connect(anna).nextRaw() as ServerFrame.Drained).moments)
    }

    @Test
    fun alteDatenbankBekommtDieSpalten() {
        val file = Files.createTempDirectory("kumpelfunk-old").resolve("old.db")
        DriverManager.getConnection("jdbc:sqlite:$file").use { old ->
            old.createStatement().use {
                it.execute("CREATE TABLE blobs (id TEXT PRIMARY KEY, account_id TEXT NOT NULL, size INTEGER NOT NULL)")
                it.execute("INSERT INTO blobs VALUES ('x', 'a', 7)")
            }
        }
        repeat(2) {
            Database(file).use { db ->
                assertEquals(listOf(0), db.tx { query("SELECT moment + clip FROM blobs") { it.getInt(1) } })
                db.tx { update("INSERT OR REPLACE INTO blobs (id, account_id, size) VALUES ('y', 'a', 1)"); update("DELETE FROM blobs WHERE id = 'y'") }
                assertEquals(0, db.tx { query("SELECT count(moment + clip) FROM envelopes") { it.getInt(1) } }.single())
            }
        }
    }
}
