package de.kumpelfunk.server

import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ProxyTest {
    @TempDir
    lateinit var dir: Path

    private suspend fun ServerTest.registerFrom(forwarded: String): Int =
        http.post("/v1/register") { header("X-Forwarded-For", forwarded); setBody("{}") }.status.value

    @Test
    fun jedeAdresseHatEinenEigenenZaehler() = serverTest {
        repeat(10) { assertEquals(400, registerFrom("203.0.113.1")) }
        assertEquals(429, registerFrom("203.0.113.1"))
        assertEquals(400, registerFrom("203.0.113.2"))
    }

    @Test
    fun vorangestellteFalscheAdresseHilftNicht() = serverTest {
        repeat(10) { assertEquals(400, registerFrom("198.51.100.$it, 203.0.113.1")) }
        assertEquals(429, registerFrom("198.51.100.99, 203.0.113.1"))
    }

    @Test
    fun ipv6ZaehltJeAnschlussNichtJeAdresse() = serverTest {
        repeat(10) { assertEquals(400, registerFrom("2001:db8:1:2::$it")) }
        assertEquals(429, registerFrom("2001:db8:1:2:ffff::1"))
        assertEquals(400, registerFrom("2001:db8:1:3::1"))
    }

    @Test
    fun nurLokalErreichbarUndStummeVerbindungenWerdenGetrennt() {
        val server = createServer(dir, 0, deadAfter = 1.seconds).start(wait = false)
        try {
            val port = runBlocking { server.engine.resolvedConnectors().single().port }
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 8_000
                socket.getOutputStream().write("GET /v1/keys/anna HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
                assertTrue(String(socket.getInputStream().readAllBytes()).startsWith("HTTP/1.1 401"))
            }
            val outside = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }
                .flatMap { it.inetAddresses.toList() }.filter { it is Inet4Address && !it.isLoopbackAddress }
            for (address in outside) {
                assertFailsWith<IOException>("$address") { Socket().use { it.connect(InetSocketAddress(address, port), 1_000) } }
            }
        } finally {
            server.stop(0, 1_000)
        }
    }
}
