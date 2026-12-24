package de.kumpelfunk.core.client

import de.kumpelfunk.core.net.HttpServerApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SilentServerTest {
    /** Nimmt die Verbindung an und antwortet danach nie wieder, wie ein PC im Standby. */
    @Test
    fun toteVerbindungWirdBemerkt() = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                val socket = server.accept()
                val lines = socket.getInputStream().bufferedReader().let { reader ->
                    generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                }
                val key = lines.first { it.startsWith("Sec-WebSocket-Key:", true) }.substringAfter(":").trim()
                val hash = MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
                socket.getOutputStream().write(
                    ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: ${Base64.getEncoder().encodeToString(hash)}\r\n\r\n").toByteArray(),
                )
            }
            var opened = false
            val api = HttpServerApi.create(pingInterval = 300.milliseconds) { "http://127.0.0.1:${server.localPort}" }
            assertFailsWith<IOException> {
                withTimeout(5.seconds) { api.connect(onOpen = { opened = true }, onFrame = {}) }
            }
            assertTrue(opened)
        }
    }

    /** Ein böser Server schickt ohne Ende. Die App soll früh aufhören zu lesen, statt den Speicher zu füllen. */
    @Test
    fun endloseAntwortFuelltDenSpeicherNicht() = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val sent = AtomicLong()
            val sender = thread(isDaemon = true) {
                try {
                    server.accept().use { socket ->
                        socket.getInputStream().bufferedReader().let { reader -> while (reader.readLine().isNotEmpty()) Unit }
                        val out = socket.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n".toByteArray())
                        val part = ByteArray(64 * 1024) { ' '.code.toByte() }
                        while (sent.get() < 60L * 1024 * 1024) { out.write(part); sent.addAndGet(part.size.toLong()) }
                    }
                } catch (_: IOException) { }
            }
            val api = HttpServerApi.create { "http://127.0.0.1:${server.localPort}" }
            assertFailsWith<IOException> { withTimeout(20.seconds) { api.keyBundle("anna") } }
            sender.join(20_000)
            assertTrue(sent.get() < 20L * 1024 * 1024, "gelesen: ${sent.get()}")
        }
    }

    /** Ein Abriss ist ein Netzfehler. Als fertige Datei käme sie dem Empfänger kaputt vor. */
    @Test
    fun abgerissenerDownloadIstEinNetzfehler() = runBlocking {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                try {
                    while (true) server.accept().use { socket ->
                        socket.getInputStream().bufferedReader().let { reader -> while (!reader.readLine().isNullOrEmpty()) Unit }
                        socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 200000\r\n\r\n".toByteArray() + ByteArray(100_000))
                        Thread.sleep(20)
                    }
                } catch (_: IOException) { }
            }
            val api = HttpServerApi.create { "http://127.0.0.1:${server.localPort}" }
            repeat(20) { assertFailsWith<IOException> { withTimeout(20.seconds) { api.downloadBlob("x") } } }
        }
    }
}
