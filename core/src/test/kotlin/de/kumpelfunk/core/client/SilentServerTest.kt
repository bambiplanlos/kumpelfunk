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
}
