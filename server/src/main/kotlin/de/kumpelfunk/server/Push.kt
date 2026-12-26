package de.kumpelfunk.server

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.time.Duration
import java.util.Base64
import kotlin.io.path.readText

enum class PushResult { OK, TOKEN_GONE, RETRY }

fun interface PushSender {
    suspend fun wake(token: String): PushResult
}

class PushTimings(
    /** Höchstens ein Weckruf je Konto in dieser Zeit. */
    val intervalMillis: Long = 10_000,
    /** So lange darf ein verbundenes Handy brauchen, bevor es als eingeschlafen gilt. */
    val ackGraceMillis: Long = 10_000,
    val retryMillis: Long = 30_000,
)

/** Weckt Handys, auf die Nachrichten warten, außer es sind nur leise. Gesendet wird immer dasselbe leere Signal. */
class Push(
    private val db: Database,
    private val sender: PushSender?,
    private val timings: PushTimings,
    private val scope: CoroutineScope,
) {
    private class Pending(var again: Boolean = false)

    private val active = HashMap<String, Pending>()

    fun register(accountId: String, token: String) = db.tx {
        update("DELETE FROM push_tokens WHERE token = ? OR account_id = ?", token, accountId)
        update("INSERT INTO push_tokens (account_id, token) VALUES (?, ?)", accountId, token)
    }

    fun unregister(accountId: String) { db.tx { update("DELETE FROM push_tokens WHERE account_id = ?", accountId) } }

    fun isRegistered(accountId: String): Boolean =
        db.tx { query("SELECT 1 FROM push_tokens WHERE account_id = ?", accountId) { true } }.isNotEmpty()

    /** Stündlich und beim Start: Ein Weckruf kann verloren gehen oder das Handy war lange aus. */
    fun remind() {
        val waiting = db.tx {
            query(
                "SELECT DISTINCT e.to_account FROM envelopes e JOIN push_tokens p ON p.account_id = e.to_account " +
                    "WHERE e.quiet = 0",
            ) { it.getString(1) }
        }
        for (accountId in waiting) notify(accountId, connected = false)
    }

    /** Nach jeder neuen Nachricht. Schnell aufeinander folgende Aufrufe werden zusammengefasst. */
    fun notify(accountId: String, connected: Boolean) {
        if (sender == null) return
        synchronized(active) {
            active[accountId]?.let { it.again = true; return }
            active[accountId] = Pending()
        }
        scope.launch {
            try {
                if (connected) delay(timings.ackGraceMillis)
                do {
                    synchronized(active) { active.getValue(accountId).again = false }
                    wake(accountId)
                    delay(timings.intervalMillis)
                } while (synchronized(active) {
                        active.getValue(accountId).again.also { if (!it) active.remove(accountId) }
                    })
            } finally {
                synchronized(active) { active.remove(accountId) }
            }
        }
    }

    private suspend fun wake(accountId: String) {
        repeat(MAX_ATTEMPTS) {
            val token = db.tx {
                query(
                    "SELECT token FROM push_tokens WHERE account_id = ? " +
                        "AND EXISTS (SELECT 1 FROM envelopes WHERE to_account = ? AND quiet = 0)", accountId, accountId,
                ) { it.getString(1) }.singleOrNull()
            } ?: return
            when (sender!!.wake(token)) {
                PushResult.OK -> return
                PushResult.TOKEN_GONE -> {
                    db.tx { update("DELETE FROM push_tokens WHERE account_id = ? AND token = ?", accountId, token) }
                    return
                }
                PushResult.RETRY -> delay(timings.retryMillis)
            }
        }
    }

    private companion object { const val MAX_ATTEMPTS = 5 }
}

/** Firebase Cloud Messaging, HTTP v1. Die Zugangsdaten stehen in der Dienstkonto-Datei des Betreibers. */
class FcmSender(
    serviceAccount: Path,
    private val clock: Clock,
    private val baseUrl: String = "https://fcm.googleapis.com",
) : PushSender {
    private val account = Json.parseToJsonElement(serviceAccount.readText()).jsonObject
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    private val mutex = Mutex()
    private val log = LoggerFactory.getLogger(FcmSender::class.java)
    private var accessToken = ""
    private var expiresAt = 0L

    private fun field(name: String) = account.getValue(name).jsonPrimitive.content

    override suspend fun wake(token: String): PushResult = withContext(Dispatchers.IO) {
        try {
            val body = buildJsonObject {
                putJsonObject("message") {
                    put("token", token)
                    putJsonObject("data") { put("wake", "1") }
                    putJsonObject("android") {
                        put("priority", "HIGH")
                        // 28 Tage, mehr erlaubt Google nicht.
                        put("ttl", "2419200s")
                        // Mehrere verpasste Weckrufe fasst Google zu einem zusammen.
                        put("collapse_key", "wake")
                    }
                }
            }
            val url = "$baseUrl/v1/projects/${field("project_id")}/messages:send"
            val answer = post(url, "application/json", body.toString(), accessToken())
            val status = answer.statusCode()
            when {
                status == 200 -> PushResult.OK
                // Nur wenn es wirklich an der Kennung liegt. Bei einem falsch eingestellten Projekt
                // gingen sonst die Kennungen aller Handys verloren.
                status == 404 || "\"message.token\"" in answer.body() || "SENDER_ID_MISMATCH" in answer.body() ->
                    PushResult.TOKEN_GONE
                else -> {
                    log.warn("Push abgelehnt: HTTP {}", status)
                    if (status == 401) mutex.withLock { expiresAt = 0 }
                    PushResult.RETRY
                }
            }
        } catch (_: IOException) {
            PushResult.RETRY
        }
    }

    private suspend fun accessToken(): String = mutex.withLock {
        val now = clock.instant().epochSecond
        if (now < expiresAt) return@withLock accessToken
        val form = "grant_type=" + URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", "UTF-8") +
            "&assertion=" + URLEncoder.encode(jwt(now), "UTF-8")
        val answer = post(field("token_uri"), "application/x-www-form-urlencoded", form, null)
        if (answer.statusCode() != 200) throw IOException("token request failed: ${answer.statusCode()}")
        val json = Json.parseToJsonElement(answer.body()).jsonObject
        accessToken = json.getValue("access_token").jsonPrimitive.content
        expiresAt = now + json.getValue("expires_in").jsonPrimitive.long - 60
        accessToken
    }

    private fun jwt(now: Long): String {
        fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val header = buildJsonObject { put("alg", "RS256"); put("typ", "JWT") }
        val claims: JsonObject = buildJsonObject {
            put("iss", field("client_email"))
            put("scope", "https://www.googleapis.com/auth/firebase.messaging")
            put("aud", field("token_uri"))
            put("iat", now)
            put("exp", now + 3_600)
        }
        val content = encode(header.toString().toByteArray()) + "." + encode(claims.toString().toByteArray())
        val pem = field("private_key").lines().filterNot { it.startsWith("-----") }.joinToString("").trim()
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)))
        val signature = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(content.toByteArray()) }.sign()
        return content + "." + encode(signature)
    }

    private fun post(url: String, type: String, body: String, bearer: String?): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(20)).header("Content-Type", type)
            .POST(HttpRequest.BodyPublishers.ofString(body))
        if (bearer != null) request.header("Authorization", "Bearer $bearer")
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }
}
