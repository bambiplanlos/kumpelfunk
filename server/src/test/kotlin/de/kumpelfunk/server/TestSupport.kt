package de.kumpelfunk.server

import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.wire.ChallengeRequest
import de.kumpelfunk.core.wire.ChallengeResponse
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.RegisterResponse
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SessionRequest
import de.kumpelfunk.core.wire.SessionResponse
import de.kumpelfunk.core.wire.WireJson
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.serializer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class TestClock(var now: Instant = Instant.parse("2026-12-19T12:00:00Z")) : Clock() {
    /** Läuft bei jedem Lesen der Uhr. Damit greift ein Test mitten in einen Ablauf des Servers ein. */
    @Volatile var onRead: () -> Unit = {}
    override fun instant(): Instant {
        onRead()
        return now
    }
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId) = this
    fun advance(duration: Duration) { now += duration }
}

class TestUser(val name: String) {
    val engine = SignalCryptoEngine(InMemoryKumpelfunkStore())
    val keys: KeyUpload = engine.createAccountKeys()
    var accountId = ""
    var token = ""
}

class TestSocket(val session: DefaultClientWebSocketSession) {
    suspend fun send(frame: ClientFrame) = session.send(Frame.Text(frame.encode()))

    /** Nächster Frame außer dem Hinweis, dass nichts mehr wartet. */
    suspend fun next(): ServerFrame {
        while (true) nextRaw().let { if (it !is ServerFrame.Drained) return it }
    }

    suspend fun nextRaw(): ServerFrame = withContext(Dispatchers.Default) {
        withTimeout(5_000) { ServerFrame.decode((session.incoming.receive() as Frame.Text).readText()) }
    }

    /** Es kommt nichts weiter an. */
    suspend fun assertSilent() = withContext(Dispatchers.Default) {
        val frame = withTimeoutOrNull(300) {
            var frame = session.incoming.receiveCatching().getOrNull()
            while (frame is Frame.Text && "\"drained\"" in frame.readText()) frame = session.incoming.receiveCatching().getOrNull()
            frame
        }
        check(frame == null) { "unerwartet: " + (frame as? Frame.Text)?.readText() }
    }

    suspend fun awaitClosed() = withContext(Dispatchers.Default) { withTimeout(5_000) { session.closeReason.await() } }
    suspend fun close() = session.close()
}

class ServerTest(val http: HttpClient, val db: Database, val clock: TestClock, val dir: Path, val push: Push, val slips: Slips) {
    suspend inline fun <reified T> post(path: String, body: T, token: String? = null): HttpResponse =
        http.post(path) {
            contentType(ContentType.Application.Json)
            token?.let { bearerAuth(it) }
            setBody(WireJson.encodeToString(serializer<T>(), body))
        }

    suspend inline fun <reified T> HttpResponse.read(): T = WireJson.decodeFromString(serializer<T>(), bodyAsText())

    fun invite(): String = Accounts(db, clock, NameHash.load(dir)).createInvite()

    suspend fun register(user: TestUser, invite: String = invite()): HttpResponse =
        post("/v1/register", RegisterRequest(invite, user.name, user.engine.authPublicKey(), user.keys))

    suspend fun nonce(name: String): ByteArray =
        post("/v1/auth/challenge", ChallengeRequest(name)).read<ChallengeResponse>().nonce

    suspend fun login(user: TestUser, nonce: ByteArray): HttpResponse =
        post("/v1/auth/session", SessionRequest(user.name, nonce, user.engine.signChallenge(user.name, nonce)))

    suspend fun user(name: String): TestUser {
        val user = TestUser(name)
        user.accountId = register(user).read<RegisterResponse>().accountId
        user.token = login(user, nonce(name)).read<SessionResponse>().token
        return user
    }

    suspend fun connect(user: TestUser) =
        TestSocket(http.webSocketSession("/v1/ws") { bearerAuth(user.token) })

    fun count(table: String) = db.tx { query("SELECT count(*) FROM $table") { it.getInt(1) }.single() }

    suspend fun keys(name: String, token: String?) = http.get("/v1/keys/$name") { token?.let { bearerAuth(it) } }
}

fun serverTest(
    limits: Limits = Limits(),
    push: PushSender? = null,
    timings: PushTimings = PushTimings(),
    relay: Relay? = null,
    block: suspend ServerTest.() -> Unit,
) {
    val dir = Files.createTempDirectory("kumpelfunk-test")
    val clock = TestClock()
    val slips = Slips(clock, limits)
    try {
        Database(dir.resolve("kumpelfunk.db")).use { db ->
            testApplication {
                lateinit var pusher: Push
                application { pusher = kumpelfunkModule(db, clock, dir.resolve("blobs"), limits, push, timings, relay = relay, slips = slips) }
                startApplication()
                ServerTest(createClient { install(WebSockets) }, db, clock, dir, pusher, slips).block()
            }
        }
    } finally {
        dir.toFile().deleteRecursively()
    }
}
