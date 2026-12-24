package de.kumpelfunk.server

import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.Duration
import kotlin.io.path.listDirectoryEntries
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class BlobsTest {
    private val limit = 30 * 1024 * 1024

    private suspend fun ServerTest.upload(data: ByteArray, token: String?): HttpResponse =
        http.post("/v1/blobs") { token?.let { bearerAuth(it) }; setBody(data) }

    private suspend fun ServerTest.download(id: String, token: String?): HttpResponse =
        http.get("/v1/blobs/$id") { token?.let { bearerAuth(it) } }

    private fun ServerTest.files() = dir.resolve("blobs").let { if (Files.exists(it)) it.listDirectoryEntries() else emptyList() }

    @Test
    fun hochladenHerunterladenLoeschen() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        val data = Random(1).nextBytes(300_000)
        val response = upload(data, anna.token)
        assertEquals(201, response.status.value)
        val id = response.read<BlobResponse>().blobId
        assertEquals(43, id.length)
        assertContentEquals(data, download(id, bob.token).bodyAsBytes())
        assertEquals(204, http.delete("/v1/blobs/$id") { bearerAuth(bob.token) }.status.value)
        assertEquals(404, download(id, bob.token).status.value)
        assertEquals(0, files().size)
    }

    @Test
    fun ohneAnmeldungNichts() = serverTest {
        val anna = user("anna")
        val id = upload(byteArrayOf(1), anna.token).read<BlobResponse>().blobId
        assertEquals(401, upload(byteArrayOf(1), null).status.value)
        assertEquals(401, download(id, null).status.value)
        assertEquals(401, http.delete("/v1/blobs/$id").status.value)
        assertEquals(1, files().size)
    }

    @Test
    fun groessengrenze() = serverTest {
        val anna = user("anna")
        assertEquals(201, upload(ByteArray(limit), anna.token).status.value)
        assertEquals(413, upload(ByteArray(limit + 1), anna.token).status.value)
        assertEquals(1, files().size)
    }

    @Test
    fun boeseIdsFuehrenNichtAusDemOrdner() = serverTest {
        val anna = user("anna")
        for (id in listOf("..%2Fkumpelfunk.db", "..", "..%5Ckumpelfunk.db", "a".repeat(42) + ".", "a".repeat(43))) {
            assertEquals(404, download(id, anna.token).status.value, id)
        }
    }

    /** Langsam ist erlaubt, nur Stillstand nicht. Und der Platz wird danach wieder frei. */
    @Test
    fun langsamerUploadKommtAnStockenderNicht() = serverTest {
        val anna = user("anna")
        val limits = Limits(uploadsAtOnce = 1, uploadStall = 700.milliseconds)
        val blobs = Blobs(dir.resolve("blobs"), db, clock, limits)
        withContext(Dispatchers.Default) {
            val stuck = ByteChannel(autoFlush = true).also { it.writeFully(ByteArray(10)) }
            assertEquals(Blobs.Saved.Busy, blobs.save(anna.accountId, stuck, 100))
            assertEquals(0, files().size)
            val slow = ByteChannel(autoFlush = true)
            launch { repeat(8) { slow.writeFully(ByteArray(10)); delay(200) }; slow.flushAndClose() }
            assertTrue(blobs.save(anna.accountId, slow, 80) is Blobs.Saved.Ok)
        }
    }

    @Test
    fun nach30TagenGeloescht() = serverTest {
        val anna = user("anna")
        upload(byteArrayOf(1), anna.token)
        val blobs = Blobs(dir.resolve("blobs"), db, clock)
        clock.advance(Duration.ofDays(30).minusSeconds(1))
        blobs.cleanup()
        assertEquals(1, files().size)
        clock.advance(Duration.ofSeconds(1))
        blobs.cleanup()
        assertEquals(0, files().size)
    }
}
