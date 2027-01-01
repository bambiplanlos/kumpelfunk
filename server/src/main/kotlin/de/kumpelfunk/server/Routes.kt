package de.kumpelfunk.server

import de.kumpelfunk.core.crypto.AuthSignature
import de.kumpelfunk.core.crypto.KeySignatures
import de.kumpelfunk.core.wire.ChallengeRequest
import de.kumpelfunk.core.wire.ChallengeResponse
import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.ErrorResponse
import de.kumpelfunk.core.wire.InviteCode
import de.kumpelfunk.core.wire.InviteRequest
import de.kumpelfunk.core.wire.InviteResponse
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.PushTokenRequest
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.RegisterResponse
import de.kumpelfunk.core.wire.RestoreRequest
import de.kumpelfunk.core.wire.SessionRequest
import de.kumpelfunk.core.wire.SessionResponse
import de.kumpelfunk.core.wire.SignedKeysUpload
import de.kumpelfunk.core.wire.Username
import de.kumpelfunk.core.wire.WireJson
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.readRemaining
import io.ktor.websocket.CloseReason
import io.ktor.websocket.close
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.io.readByteArray
import kotlinx.serialization.serializer
import java.nio.file.Path
import java.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private const val MAX_JSON = 128 * 1024L
private const val MAX_ONE_TIME_KEYS = 100
private const val MAX_PUSH_TOKEN = 4_096

/** Antwort mit Fehlercode, die überall in einer Route geworfen werden kann. */
class ApiException(val status: HttpStatusCode, val code: String = "", val until: Long? = null) : Exception()

private fun badRequest(): Nothing = throw ApiException(HttpStatusCode.BadRequest, ErrorCodes.BAD_REQUEST)

class Services(
    db: Database,
    clock: Clock,
    blobDir: Path,
    limits: Limits,
    val push: Push,
    names: NameHash,
    val slips: Slips,
) {
    val accounts = Accounts(db, clock, names, slips)
    val invites = Invites(db, clock)
    val auth = Auth(accounts, clock)
    val limiter = RateLimiter(clock)
    val blobs = Blobs(blobDir, db, clock, limits)
    val delivery = Delivery(db, accounts, clock, limiter, limits, push, slips)

    fun limit(key: String, perMinute: Int) {
        if (!limiter.allow(key, perMinute)) throw ApiException(HttpStatusCode.TooManyRequests)
    }

    fun session(call: ApplicationCall): Session {
        val header = call.request.headers[HttpHeaders.Authorization].orEmpty()
        return auth.session(header.removePrefix("Bearer ")) ?: throw ApiException(HttpStatusCode.Unauthorized)
    }
}

suspend inline fun <reified T> ApplicationCall.respondJson(status: HttpStatusCode, body: T) =
    respondText(WireJson.encodeToString(serializer<T>(), body), ContentType.Application.Json, status)

private suspend inline fun <reified T> ApplicationCall.receiveJson(): T {
    val bytes = receiveChannel().readRemaining(MAX_JSON + 1).readByteArray()
    if (bytes.size > MAX_JSON) badRequest()
    return try {
        WireJson.decodeFromString(serializer<T>(), bytes.decodeToString())
    } catch (_: IllegalArgumentException) {
        badRequest()
    }
}

private fun valid(keys: List<OneTimeKey>) =
    keys.size <= MAX_ONE_TIME_KEYS && keys.all { it.id > 0 && AuthSignature.isValidKey(it.publicKey) }

private fun valid(keys: KeyUpload) =
    KeySignatures.valid(keys.identityKey, keys.signedPreKey, keys.kyberPreKey) && valid(keys.oneTimeKeys)

fun Application.kumpelfunkModule(
    db: Database,
    clock: Clock,
    blobDir: Path,
    limits: Limits = Limits(),
    pushSender: PushSender? = null,
    pushTimings: PushTimings = PushTimings(),
    names: NameHash = NameHash.load(blobDir.toAbsolutePath().parent),
    relay: Relay? = null,
    slips: Slips = Slips(clock, limits),
): Push {
    val services = Services(db, clock, blobDir, limits, Push(db, pushSender, pushTimings, this), names, slips)
    val accounts = services.accounts

    install(WebSockets) {
        // Jeder Ping weckt ein schlafendes Handy, deshalb selten.
        pingPeriod = 4.minutes
        timeout = 1.minutes
        maxFrameSize = MAX_JSON
    }
    launch {
        while (true) {
            try {
                cleanup(db, clock.instant())
                services.blobs.cleanup()
            } catch (e: Exception) {
                log.warn("Aufräumen fehlgeschlagen: {}", e.javaClass.simpleName)
            }
            services.delivery.wakeAll()
            try {
                services.push.remind()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log.warn("Erinnern fehlgeschlagen: {}", e.javaClass.simpleName)
            }
            delay(1.hours)
        }
    }
    launch {
        while (true) {
            try {
                cleanupMoments(db, clock.instant())
                services.blobs.cleanupMoments()
            } catch (e: Exception) {
                log.warn("Aufräumen der Momente fehlgeschlagen: {}", e.javaClass.simpleName)
            }
            delay(5.minutes)
        }
    }
    launch {
        while (true) {
            delay(1.minutes)
            services.limiter.purge()
            services.slips.purge()
            try {
                accounts.forgetGoneSlips()
            } catch (e: Exception) {
                log.warn("Aufräumen der Zettel fehlgeschlagen: {}", e.javaClass.simpleName)
            }
        }
    }
    install(StatusPages) {
        exception<ApiException> { call, e -> call.respondJson(e.status, ErrorResponse(e.code, e.until)) }
        // Ktor würde sonst den Pfad samt Benutzernamen protokollieren.
        exception<Throwable> { call, e ->
            if (e is CancellationException) throw e
            call.application.log.warn("Unerwarteter Fehler: {}", e.javaClass.simpleName)
            call.respondJson(HttpStatusCode.InternalServerError, ErrorResponse(""))
        }
    }
    routing {
        post("/v1/register") {
            services.limit("register:" + call.clientIp(), 10)
            val request = call.receiveJson<RegisterRequest>()
            if (Username.normalize(request.username) != request.username ||
                !AuthSignature.isValidKey(request.authKey) || !valid(request.keys)
            ) {
                badRequest()
            }
            when (val result = accounts.register(request)) {
                is Registration.Ok -> call.respondJson(HttpStatusCode.Created, RegisterResponse(result.accountId))
                Registration.BadInvite -> throw ApiException(HttpStatusCode.Forbidden, ErrorCodes.BAD_INVITE)
                Registration.NameTaken -> throw ApiException(HttpStatusCode.Conflict, ErrorCodes.NAME_TAKEN)
            }
        }
        post("/v1/account/restore") {
            services.limit("login:" + call.clientIp(), 30)
            val request = call.receiveJson<RestoreRequest>()
            if (!AuthSignature.isValidKey(request.authKey) || !valid(request.keys)) badRequest()
            // Ging nur die Antwort verloren, gilt schon der neue Schlüssel, den sonst niemand kennt.
            val known = accounts.authKey(request.username)
            if (known != null && known.second.contentEquals(request.authKey)) {
                return@post call.respondJson(HttpStatusCode.OK, RegisterResponse(known.first))
            }
            val identity = known?.let { accounts.identityKey(it.first) }
            val proven = services.auth.redeem(request.username, request.nonce) && identity != null &&
                AuthSignature.verifyRestore(identity, request.username, request.nonce, request.signature)
            if (!proven) throw ApiException(HttpStatusCode.Unauthorized)
            if (!identity.contentEquals(request.keys.identityKey)) badRequest()
            // Schon vorher: Bräche es gleich danach ab, hielte der nächste Versuch den Umzug für erledigt und die Dateien blieben liegen.
            services.blobs.deleteClips(known!!.first)
            // Zwei Umzüge zugleich: Nur der erste gilt.
            val next = accounts.restore(known.first, request) ?: throw ApiException(HttpStatusCode.Unauthorized)
            services.blobs.deleteClips(next)
            services.delivery.wakeAll()
            call.respondJson(HttpStatusCode.OK, RegisterResponse(next))
        }
        post("/v1/auth/challenge") {
            services.limit("auth:" + call.clientIp(), 60)
            val username = Username.normalize(call.receiveJson<ChallengeRequest>().username) ?: badRequest()
            call.respondJson(HttpStatusCode.OK, ChallengeResponse(services.auth.challenge(username)))
        }
        post("/v1/auth/session") {
            services.limit("login:" + call.clientIp(), 30)
            val request = call.receiveJson<SessionRequest>()
            val token = services.auth.login(request.username, request.nonce, request.signature)
                ?: throw ApiException(HttpStatusCode.Unauthorized)
            call.respondJson(HttpStatusCode.OK, SessionResponse(token))
        }
        post("/v1/invites") {
            val session = services.session(call)
            services.limit("invites:" + session.accountId, 10)
            val code = call.receiveJson<InviteRequest>().code
            if (!InviteCode.isValid(code)) badRequest()
            when (val result = services.invites.create(session.username, code)) {
                is Invited.Ok -> call.respondJson(HttpStatusCode.Created, InviteResponse(result.expiresAt))
                is Invited.Limit -> throw ApiException(HttpStatusCode.TooManyRequests, ErrorCodes.INVITE_LIMIT, result.until)
                Invited.Off -> throw ApiException(HttpStatusCode.Forbidden, ErrorCodes.INVITES_OFF)
            }
        }
        post("/v1/calls/credentials") {
            val session = services.session(call)
            if (relay == null) throw ApiException(HttpStatusCode.ServiceUnavailable)
            services.limit("calls:" + session.accountId, 10)
            call.respondJson(HttpStatusCode.OK, relay.access(clock, session.accountId))
        }
        get("/v1/keys/{username}") {
            val session = services.session(call)
            services.limit("keys:" + session.accountId, 60)
            val bundle = accounts.takeBundle(call.parameters["username"].orEmpty())
                ?: throw ApiException(HttpStatusCode.NotFound, ErrorCodes.UNKNOWN_USER)
            services.delivery.wake(bundle.accountId)
            call.respondJson(HttpStatusCode.OK, bundle)
        }
        post("/v1/keys/one-time") {
            val session = services.session(call)
            services.limit("upload-keys:" + session.accountId, 30)
            val keys = call.receiveJson<List<OneTimeKey>>()
            if (!valid(keys)) badRequest()
            accounts.addOneTimeKeys(session.accountId, keys)
            call.respond(HttpStatusCode.NoContent)
        }
        put("/v1/keys/signed") {
            val session = services.session(call)
            services.limit("upload-keys:" + session.accountId, 30)
            val keys = call.receiveJson<SignedKeysUpload>()
            val identity = accounts.identityKey(session.accountId)
            if (!KeySignatures.valid(identity, keys.signedPreKey, keys.kyberPreKey)) badRequest()
            accounts.replaceSignedKeys(session.accountId, keys)
            call.respond(HttpStatusCode.NoContent)
        }
        put("/v1/push-token") {
            val session = services.session(call)
            services.limit("push:" + session.accountId, 30)
            val token = call.receiveJson<PushTokenRequest>().token
            if (token.isBlank() || token.length > MAX_PUSH_TOKEN) badRequest()
            services.push.register(session.accountId, token)
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/v1/push-token") {
            services.push.unregister(services.session(call).accountId)
            call.respond(HttpStatusCode.NoContent)
        }
        put("/v1/blocks/{username}") {
            val session = services.session(call)
            services.limit("blocks:" + session.accountId, 120)
            if (!accounts.block(session.accountId, call.parameters["username"].orEmpty())) {
                throw ApiException(HttpStatusCode.NotFound, ErrorCodes.UNKNOWN_USER)
            }
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/v1/blocks/{username}") {
            val session = services.session(call)
            services.limit("blocks:" + session.accountId, 120)
            accounts.unblock(session.accountId, call.parameters["username"].orEmpty())
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/v1/account") {
            val session = services.session(call)
            accounts.deleteOwn(session.accountId).forEach(services.blobs::delete)
            services.delivery.wakeAll()
            call.respond(HttpStatusCode.NoContent)
        }
        post("/v1/blobs") {
            val session = services.session(call)
            services.limit("blobs:" + session.accountId, 60)
            val tooLarge = ApiException(HttpStatusCode.PayloadTooLarge, ErrorCodes.TOO_LARGE)
            val kind = when {
                call.parameters["clip"] == "1" -> BlobKind.CLIP
                call.parameters["moment"] == "1" -> BlobKind.MOMENT
                else -> BlobKind.NORMAL
            }
            if ((call.request.contentLength() ?: 0) > kind.max) throw tooLarge
            when (val saved = services.blobs.save(session.accountId, call.receiveChannel(), call.request.contentLength(), kind)) {
                is Blobs.Saved.Ok -> call.respondJson(HttpStatusCode.Created, BlobResponse(saved.id))
                Blobs.Saved.TooLarge -> throw tooLarge
                Blobs.Saved.ClipsFull -> throw ApiException(HttpStatusCode.PayloadTooLarge, ErrorCodes.CLIPS_FULL)
                Blobs.Saved.Busy -> throw ApiException(HttpStatusCode.TooManyRequests)
            }
        }
        get("/v1/blobs/{id}") {
            services.session(call)
            val file = services.blobs.served(call.parameters["id"].orEmpty())
                ?: throw ApiException(HttpStatusCode.NotFound)
            call.respond(LocalFileContent(file.toFile(), ContentType.Application.OctetStream))
        }
        delete("/v1/blobs/{id}") {
            val session = services.session(call)
            if (!services.blobs.deleteFor(session.accountId, call.parameters["id"].orEmpty())) throw ApiException(HttpStatusCode.Forbidden)
            call.respond(HttpStatusCode.NoContent)
        }
        webSocket("/v1/ws") {
            val session = try {
                services.session(call)
            } catch (_: ApiException) {
                return@webSocket close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "unauthorized"))
            }
            services.delivery.serve(session, this)
        }
    }
    return services.push
}
