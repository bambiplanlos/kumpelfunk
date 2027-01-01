package de.kumpelfunk.core.net

import de.kumpelfunk.core.wire.ChallengeRequest
import de.kumpelfunk.core.wire.ChallengeResponse
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ErrorResponse
import de.kumpelfunk.core.wire.InviteRequest
import de.kumpelfunk.core.wire.InviteResponse
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.PushTokenRequest
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.RegisterResponse
import de.kumpelfunk.core.wire.RelayResponse
import de.kumpelfunk.core.wire.RestoreRequest
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SessionRequest
import de.kumpelfunk.core.wire.SessionResponse
import de.kumpelfunk.core.wire.SignedKeysUpload
import de.kumpelfunk.core.wire.WireJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readRemaining
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readText
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

@Serializable
private class BlobIdResponse(val blobId: String)

/** [baseUrl] liefert die Adresse ohne Schrägstrich am Ende, z. B. https://kumpelfunk.example:8443 */
class HttpServerApi(private val http: HttpClient, private val baseUrl: () -> String) : ServerApi {
    @Volatile private var token: String? = null
    @Volatile private var socket: WebSocketSession? = null

    override suspend fun register(request: RegisterRequest): RegisterResponse =
        json(HttpMethod.Post, "/v1/register") { body(request) }

    override suspend fun restoreAccount(
        username: String, authKey: ByteArray, keys: KeyUpload, sign: (ByteArray) -> ByteArray,
    ): RegisterResponse {
        val nonce = json<ChallengeResponse>(HttpMethod.Post, "/v1/auth/challenge") { body(ChallengeRequest(username)) }.nonce
        return json(HttpMethod.Post, "/v1/account/restore") { body(RestoreRequest(username, nonce, sign(nonce), authKey, keys)) }
    }

    override suspend fun login(username: String, sign: (ByteArray) -> ByteArray) {
        val nonce = json<ChallengeResponse>(HttpMethod.Post, "/v1/auth/challenge") { body(ChallengeRequest(username)) }.nonce
        token = json<SessionResponse>(HttpMethod.Post, "/v1/auth/session") {
            body(SessionRequest(username, nonce, sign(nonce)))
        }.token
    }

    override suspend fun keyBundle(username: String): KeyBundle = json(HttpMethod.Get, "/v1/keys/$username")

    override suspend fun uploadOneTimeKeys(keys: List<OneTimeKey>) {
        call(HttpMethod.Post, "/v1/keys/one-time", { body(keys) }) { }
    }

    override suspend fun uploadSignedKeys(keys: SignedKeysUpload) {
        call(HttpMethod.Put, "/v1/keys/signed", { body(keys) }) { }
    }

    override suspend fun uploadBlob(data: ByteArray): String =
        json<BlobIdResponse>(HttpMethod.Post, "/v1/blobs") { setBody(data) }.blobId

    override suspend fun uploadMoment(data: ByteArray): String =
        json<BlobIdResponse>(HttpMethod.Post, "/v1/blobs?moment=1") { setBody(data) }.blobId

    override suspend fun uploadClip(data: ByteArray): String =
        json<BlobIdResponse>(HttpMethod.Post, "/v1/blobs?clip=1") { setBody(data) }.blobId

    override suspend fun downloadBlob(id: String, max: Long): ByteArray =
        call(HttpMethod.Get, "/v1/blobs/$id") { limited(it, max) }

    override suspend fun deleteBlob(id: String) = call(HttpMethod.Delete, "/v1/blobs/$id") { }

    override suspend fun setBlocked(username: String, blocked: Boolean) =
        call(if (blocked) HttpMethod.Put else HttpMethod.Delete, "/v1/blocks/$username") { }

    override suspend fun deleteAccount() = call(HttpMethod.Delete, "/v1/account") { }

    override suspend fun createInvite(code: String): Long =
        json<InviteResponse>(HttpMethod.Post, "/v1/invites") { body(InviteRequest(code)) }.expiresAt

    override suspend fun callRelay(): RelayResponse = json(HttpMethod.Post, "/v1/calls/credentials")

    override suspend fun setPushToken(token: String?) {
        if (token == null) call(HttpMethod.Delete, "/v1/push-token") { }
        else call(HttpMethod.Put, "/v1/push-token", { body(PushTokenRequest(token)) }) { }
    }

    override suspend fun connect(onOpen: suspend () -> Unit, onFrame: suspend (ServerFrame) -> Unit) = network {
        http.webSocket("ws" + baseUrl().removePrefix("http") + "/v1/ws", { token?.let { bearerAuth(it) } }) {
            socket = this
            try {
                onOpen()
                for (frame in incoming) if (frame is Frame.Text) onFrame(ServerFrame.decode(frame.readText()))
            } finally {
                socket = null
            }
        }
    }

    override suspend fun send(frame: ClientFrame) = network {
        (socket ?: throw IOException("not connected")).send(Frame.Text(frame.encode()))
    }

    private inline fun <reified T> HttpRequestBuilder.body(value: T) {
        contentType(ContentType.Application.Json)
        setBody(WireJson.encodeToString(serializer<T>(), value))
    }

    private suspend inline fun <reified T> json(
        method: HttpMethod, path: String, noinline configure: HttpRequestBuilder.() -> Unit = {},
    ): T = call(method, path, configure) { WireJson.decodeFromString(serializer<T>(), limited(it, MAX_ANSWER).decodeToString()) }

    private suspend fun <T> call(
        method: HttpMethod, path: String, configure: HttpRequestBuilder.() -> Unit = {}, read: suspend (HttpResponse) -> T,
    ): T = network {
        // Mit request() statt prepareRequest() läge die ganze Antwort schon im Speicher, bevor [limited] zählt.
        http.prepareRequest(baseUrl() + path) {
            this.method = method
            token?.let { bearerAuth(it) }
            configure()
        }.execute { response ->
            if (!response.status.isSuccess()) {
                val error = try {
                    WireJson.decodeFromString(ErrorResponse.serializer(), limited(response, MAX_ANSWER).decodeToString())
                } catch (_: IllegalArgumentException) {
                    ErrorResponse("")
                }
                throw ApiRejected(response.status.value, error.code, error.until)
            }
            read(response)
        }
    }

    /** Eine übergroße Antwort soll nicht den Speicher füllen und die App abstürzen lassen. */
    private suspend fun limited(response: HttpResponse, max: Long): ByteArray {
        if ((response.contentLength() ?: 0) > max) {
            response.cancel()
            throw AnswerTooLargeException()
        }
        val body = response.bodyAsChannel()
        val bytes = body.readRemaining(max + 1).readByteArray()
        // Mit Grenze meldet Ktor einen Abriss nicht immer von selbst.
        body.closedCause?.let { throw IOException("connection lost", it) }
        if (bytes.size > max) {
            // Ohne das wartet Ktor beim Aufräumen manchmal für immer auf den Rest.
            response.cancel()
            throw AnswerTooLargeException()
        }
        // Ein Abriss unter Last sieht manchmal aus wie ein normales Ende.
        val announced = response.contentLength()
        if (announced != null && announced != bytes.size.toLong()) {
            response.cancel()
            throw IOException("answer incomplete")
        }
        return bytes
    }

    /** Macht aus allen Verbindungsfehlern eine [IOException], auch aus Abbrüchen durch die Gegenseite. */
    private suspend fun <T> network(block: suspend () -> T): T = try {
        block()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        if (e is ApiRejected || e is IOException) throw e
        throw IOException("connection failed", e)
    }

    companion object {
        private const val MAX_ANSWER = 256L * 1024

        fun create(pingInterval: Duration = 60.seconds, baseUrl: () -> String): HttpServerApi = HttpServerApi(
            HttpClient(OkHttp) {
                // Muss an OkHttp selbst gehen, die Einstellung des WebSockets-Plugins bleibt dort wirkungslos.
                engine { config { pingInterval(pingInterval.toJavaDuration()) } }
                install(WebSockets)
                install(HttpTimeout) {
                    connectTimeoutMillis = 10_000
                    socketTimeoutMillis = 30_000
                }
            },
            baseUrl,
        )
    }
}
