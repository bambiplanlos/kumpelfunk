package de.kumpelfunk.server

import com.sun.net.httpserver.HttpServer
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.PushTokenRequest
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.WireJson
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PushTest {
    private class FakeSender(vararg results: PushResult) : PushSender {
        private val queue = ArrayDeque(results.toList())
        val tokens = CopyOnWriteArrayList<String>()
        override suspend fun wake(token: String): PushResult {
            tokens += token
            return queue.removeFirstOrNull() ?: PushResult.OK
        }
    }

    private val timings = PushTimings(intervalMillis = 400, ackGraceMillis = 700, retryMillis = 100)
    private fun message(id: String, to: TestUser) = ClientFrame.Send(id, to.name, to.accountId, 3, byteArrayOf(1))
    private fun pushTest(sender: PushSender, block: suspend ServerTest.() -> Unit) =
        serverTest(push = sender, timings = timings, block = block)

    private suspend fun ServerTest.token(user: TestUser, token: String) = http.put("/v1/push-token") {
        bearerAuth(user.token)
        setBody(WireJson.encodeToString(PushTokenRequest.serializer(), PushTokenRequest(token)))
    }.status.value

    private suspend fun pause(millis: Long) = withContext(Dispatchers.Default) { delay(millis) }

    @Test
    fun schlafendesHandyWirdGewecktVerbundenesNicht() {
        val sender = FakeSender()
        pushTest(sender) {
            val (anna, bob) = user("anna") to user("bob")
            assertEquals(204, token(bob, "tok-bob"))
            val a = connect(anna)
            val b = connect(bob)
            a.send(message("m1", bob)); a.next()
            b.next(); b.send(ClientFrame.Ack("anna", "m1")); a.next()
            pause(900)
            assertEquals(emptyList(), sender.tokens.toList())
            b.close()
            pause(200)
            a.send(message("m2", bob)); a.next()
            pause(200)
            assertEquals(listOf("tok-bob"), sender.tokens.toList())
        }
    }

    @Test
    fun vieleNachrichtenErgebenZweiWeckrufe() {
        val sender = FakeSender()
        pushTest(sender) {
            val (anna, bob) = user("anna") to user("bob")
            token(bob, "t")
            val a = connect(anna)
            repeat(5) { a.send(message("m$it", bob)); a.next() }
            pause(200)
            assertEquals(1, sender.tokens.size)
            pause(1_200)
            assertEquals(2, sender.tokens.size)
        }
    }

    @Test
    fun verbundenesAberStummesHandyWirdDochGeweckt() {
        val sender = FakeSender()
        pushTest(sender) {
            val (anna, bob) = user("anna") to user("bob")
            token(bob, "t")
            connect(bob)
            connect(anna).apply { send(message("m1", bob)); next() }
            pause(150)
            assertEquals(0, sender.tokens.size)
            pause(700)
            assertTrue(sender.tokens.isNotEmpty())
        }
    }

    @Test
    fun wartendeNachrichtenWeckenSpaeterErneut() {
        val sender = FakeSender()
        pushTest(sender) {
            val (anna, bob) = user("anna") to user("bob")
            val eve = user("eve")
            token(bob, "bob"); token(eve, "eve")
            connect(anna).apply { send(message("m1", bob)); next() }
            pause(700)
            assertEquals(listOf("bob"), sender.tokens.toList())
            push.remind()
            pause(200)
            assertEquals(listOf("bob", "bob"), sender.tokens.toList())
        }
    }

    @Test
    fun ungueltigerTokenWirdVergessenUndFehlerWiederholt() {
        val sender = FakeSender(PushResult.RETRY, PushResult.RETRY, PushResult.TOKEN_GONE)
        pushTest(sender) {
            val (anna, bob) = user("anna") to user("bob")
            token(bob, "t")
            connect(anna).apply { send(message("m1", bob)); next() }
            pause(900)
            assertEquals(3, sender.tokens.size)
            assertEquals(0, count("push_tokens"))
        }
    }

    @Test
    fun blockierteUndAbgemeldeteWeckenNicht() {
        val sender = FakeSender()
        pushTest(sender) {
            val (anna, bob) = user("anna") to user("bob")
            token(bob, "t")
            http.put("/v1/blocks/anna") { bearerAuth(bob.token) }
            val a = connect(anna)
            a.send(message("m1", bob))
            assertEquals(ServerFrame.Accepted("m1"), a.next())
            http.delete("/v1/blocks/anna") { bearerAuth(bob.token) }
            assertEquals(204, http.delete("/v1/push-token") { bearerAuth(bob.token) }.status.value)
            a.send(message("m2", bob)); a.next()
            pause(600)
            assertEquals(0, sender.tokens.size)
        }
    }

    @Test
    fun tokenGehoertImmerNurZumLetztenKonto() = pushTest(FakeSender()) {
        val (anna, bob) = user("anna") to user("bob")
        token(anna, "handy"); token(bob, "handy")
        assertEquals(1, count("push_tokens"))
        assertEquals(400, token(bob, ""))
        assertEquals(400, token(bob, "x".repeat(5_000)))
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        assertEquals(0, count("push_tokens"))
    }

    @TempDir
    lateinit var dir: Path

    @Test
    fun googleErfaehrtNurDasNoetigste() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val bodies = CopyOnWriteArrayList<Triple<String, String, String>>()
        val answers = ArrayDeque(
            listOf(
                200 to "{}", 200 to "{}", 404 to "{}", 503 to "{}",
                400 to """{"error":{"details":[{"fieldViolations":[{"field":"message.token"}]}]}}""",
                403 to """{"error":{"details":[{"errorCode":"SENDER_ID_MISMATCH"}]}}""",
                // Falsch eingestelltes Projekt: Dafür kann das Handy nichts.
                400 to "{}", 403 to """{"error":{"status":"PERMISSION_DENIED"}}""",
            ),
        )
        val google = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        google.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            bodies += Triple(exchange.requestURI.path, exchange.requestHeaders.getFirst("Authorization").orEmpty(), body)
            val (status, answer) = if (exchange.requestURI.path == "/token") 200 to """{"access_token":"geheim","expires_in":3600}"""
            else answers.removeFirst()
            exchange.sendResponseHeaders(status, answer.length.toLong())
            exchange.responseBody.use { it.write(answer.toByteArray()) }
        }
        google.start()
        try {
            val url = "http://127.0.0.1:${google.address.port}"
            val pem = "-----BEGIN PRIVATE KEY-----\\n" + Base64.getEncoder().encodeToString(pair.private.encoded) + "\\n-----END PRIVATE KEY-----\\n"
            val file = dir.resolve("konto.json")
            file.writeText("""{"type":"service_account","project_id":"projekt","client_email":"dienst@projekt","private_key":"$pem","token_uri":"$url/token"}""")
            val sender = FcmSender(file, TestClock(), url)
            runBlocking {
                assertEquals(PushResult.OK, sender.wake("geraet"))
                assertEquals(PushResult.OK, sender.wake("geraet"))
                assertEquals(PushResult.TOKEN_GONE, sender.wake("geraet"))
                assertEquals(PushResult.RETRY, sender.wake("geraet"))
                repeat(2) { assertEquals(PushResult.TOKEN_GONE, sender.wake("geraet")) }
                repeat(2) { assertEquals(PushResult.RETRY, sender.wake("geraet")) }
            }
            assertEquals(1, bodies.count { it.first == "/token" })
            val jwt = URLDecoder.decode(bodies[0].third.substringAfter("assertion="), "UTF-8").split(".")
            val valid = Signature.getInstance("SHA256withRSA").apply {
                initVerify(pair.public)
                update("${jwt[0]}.${jwt[1]}".toByteArray())
            }.verify(Base64.getUrlDecoder().decode(jwt[2]))
            assertTrue(valid)

            val (path, auth, body) = bodies[1]
            assertEquals("/v1/projects/projekt/messages:send", path)
            assertEquals("Bearer geheim", auth)
            val expected = """{"message":{"token":"geraet","data":{"wake":"1"},
                "android":{"priority":"HIGH","ttl":"2419200s","collapse_key":"wake"}}}"""
            assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(body))
        } finally {
            google.stop(0)
        }
        runBlocking { assertEquals(PushResult.RETRY, FcmSender(dir.resolve("konto.json"), TestClock(), "http://127.0.0.1:1").wake("x")) }
        assertFalse(bodies.any { "anna" in it.third })
    }
}
