package de.kumpelfunk.server

import de.kumpelfunk.core.wire.RestoreRequest
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.ErrorResponse
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.SignedKeysUpload
import de.kumpelfunk.core.wire.WireJson
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.put
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.time.Duration
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountsTest {
    @Test
    fun registrierungUndAnmeldungKlappen() = serverTest {
        val anna = user("anna")
        val response = keys("anna", anna.token)
        assertEquals(200, response.status.value)
        val bundle = response.read<KeyBundle>()
        assertEquals(anna.accountId, bundle.accountId)
        assertContentEquals(anna.keys.identityKey, bundle.identityKey)
    }

    @Test
    fun einladungGiltNurEinmal() = serverTest {
        val code = invite()
        assertEquals(201, register(TestUser("anna"), code).status.value)
        val second = register(TestUser("bob"), code)
        assertEquals(403, second.status.value)
        assertEquals(ErrorCodes.BAD_INVITE, second.read<ErrorResponse>().code)
    }

    @Test
    fun einladungsformIstGutLesbar() = serverTest {
        val codes = List(50) { invite() }
        for (code in codes) assertTrue(Regex("KUMPEL(-[0-9A-HJKMNP-TV-Z]{4}){3}").matches(code), code)
        assertEquals(50, codes.toSet().size)
    }

    @Test
    fun einladungFuerDreiGehtGenauDreimal() = serverTest {
        val code = Accounts(db, clock, NameHash.load(dir)).createInvite(uses = 3)
        for (name in listOf("anna", "bob", "carl")) assertEquals(201, register(TestUser(name), code).status.value)
        assertEquals(403, register(TestUser("dora"), code).status.value)
    }

    @Test
    fun dauerEinladungLaeuftNichtAb() = serverTest {
        val code = Accounts(db, clock, NameHash.load(dir)).createInvite(uses = 5, days = null)
        clock.advance(Duration.ofDays(400))
        cleanup(db, clock.instant())
        assertEquals(201, register(TestUser("anna"), code).status.value)
    }

    @Test
    fun tippfehlerfreundlicheEingabe() = serverTest {
        for ((index, change) in listOf<(String) -> String>(
            { it.lowercase() }, { it.replace("-", " ") }, { it.removePrefix("KUMPEL-") },
            { it.replace("-", "") }, { "  $it\n" },
            { "KUMPEL" + it.removePrefix("KUMPEL").replace('0', 'O').replace('1', 'l') },
        ).withIndex()) {
            val code = invite()
            assertEquals(201, register(TestUser("anna$index"), change(code)).status.value, change(code))
        }
    }

    @Test
    fun einladungLaeuftNachSiebenTagenAb() = serverTest {
        val code = invite()
        clock.advance(Duration.ofDays(7).plusSeconds(1))
        assertEquals(403, register(TestUser("anna"), code).status.value)
    }

    @Test
    fun vergebenerNameVerbrauchtEinladungNicht() = serverTest {
        user("anna")
        val code = invite()
        val taken = register(TestUser("anna"), code)
        assertEquals(409, taken.status.value)
        assertEquals(ErrorCodes.NAME_TAKEN, taken.read<ErrorResponse>().code)
        assertEquals(201, register(TestUser("anna2"), code).status.value)
    }

    @Test
    fun gleichzeitigeRegistrierungErgibtGenauEinKonto() = serverTest {
        val codes = List(5) { invite() }
        val users = List(5) { TestUser("anna") }
        val statuses = coroutineScope {
            users.zip(codes).map { (user, code) -> async { register(user, code).status.value } }.awaitAll()
        }
        assertEquals(listOf(201, 409, 409, 409, 409), statuses.sorted())
    }

    @Test
    fun ungueltigeDatenWerdenAbgelehnt() = serverTest {
        assertEquals(400, register(TestUser("Anna")).status.value)
        assertEquals(400, register(TestUser("ab")).status.value)
        assertEquals(400, http.post("/v1/register") { setBody("{kaputt") }.status.value)
        assertEquals(400, http.post("/v1/register") { setBody("x".repeat(200_000)) }.status.value)
        val user = TestUser("anna")
        val badKey = RegisterRequest(invite(), "anna", byteArrayOf(1), user.keys)
        assertEquals(400, post("/v1/register", badKey).status.value)
        val k = user.keys
        val tooMany = KeyUpload(
            k.identityKey, k.registrationId, k.signedPreKey, k.kyberPreKey,
            k.oneTimeKeys + OneTimeKey(9999, k.oneTimeKeys[0].publicKey),
        )
        val request = RegisterRequest(invite(), "anna", user.engine.authPublicKey(), tooMany)
        assertEquals(400, post("/v1/register", request).status.value)
    }

    @Test
    fun einmalschluesselWerdenVerbraucht() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        val ids = List(100) {
            if (it % 25 == 0) clock.advance(Duration.ofMinutes(1))
            keys("bob", anna.token).read<KeyBundle>().oneTimeKey!!.id
        }
        assertEquals(100, ids.toSet().size)
        clock.advance(Duration.ofMinutes(1))
        assertNull(keys("bob", anna.token).read<KeyBundle>().oneTimeKey)

        val fresh = bob.engine.createOneTimeKeys(2)
        assertEquals(204, post("/v1/keys/one-time", fresh, bob.token).status.value)
        assertEquals(fresh.first().id, keys("bob", anna.token).read<KeyBundle>().oneTimeKey!!.id)
        assertEquals(400, post("/v1/keys/one-time", bob.engine.createOneTimeKeys(101), bob.token).status.value)
    }

    @Test
    fun serverfehlerVerratenKeineNamen() = serverTest {
        val anna = user("anna")
        val logs = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(logs)
        try {
            db.tx { update("DROP TABLE one_time_keys") }
            val status = try { keys("geheimname", anna.token).status.value } catch (_: Exception) { 500 }
            assertEquals(404, status)
            user("bob2".also { db.tx { update("CREATE TABLE one_time_keys (account_id TEXT, id INTEGER, public_key BLOB)") } })
            db.tx { update("DROP TABLE one_time_keys") }
            assertEquals(500, keys("bob2", anna.token).status.value)
            assertFalse(logs.list.any { "bob2" in it.formattedMessage || "bob2" in (it.throwableProxy?.message ?: "") })
        } finally {
            root.detachAppender(logs)
        }
    }

    @Test
    fun falschSignierteSchluesselWerdenAbgelehnt() = serverTest {
        val (anna, eve) = TestUser("anna") to TestUser("eve")
        val k = anna.keys
        val mixed = KeyUpload(k.identityKey, k.registrationId, eve.keys.signedPreKey, k.kyberPreKey, k.oneTimeKeys)
        val request = RegisterRequest(invite(), "anna", anna.engine.authPublicKey(), mixed)
        assertEquals(400, post("/v1/register", request).status.value)

        val bob = user("bob")
        suspend fun put(keys: SignedKeysUpload) = http.put("/v1/keys/signed") {
            bearerAuth(bob.token)
            setBody(WireJson.encodeToString(SignedKeysUpload.serializer(), keys))
        }.status.value
        assertEquals(400, put(SignedKeysUpload(eve.keys.signedPreKey, eve.keys.kyberPreKey)))
        assertEquals(204, put(SignedKeysUpload(bob.keys.signedPreKey, bob.keys.kyberPreKey)))
    }

    @Test
    fun unbekannterNameUndFehlendeAnmeldung() = serverTest {
        val anna = user("anna")
        val missing = keys("niemand", anna.token)
        assertEquals(404, missing.status.value)
        assertEquals(ErrorCodes.UNKNOWN_USER, missing.read<ErrorResponse>().code)
        assertEquals(401, keys("anna", null).status.value)
        assertEquals(401, keys("anna", "falsch").status.value)
    }

    @Test
    fun sperrenMachtTokenUngueltigUndNamenFrei() = serverTest {
        val old = user("anna")
        assertEquals(true, Accounts(db, clock, NameHash.load(dir)).revoke("anna"))
        assertEquals(false, Accounts(db, clock, NameHash.load(dir)).revoke("anna"))
        assertEquals(401, keys("anna", old.token).status.value)
        val new = user("anna")
        assertNotEquals(old.accountId, new.accountId)
        assertEquals(401, keys("anna", old.token).status.value)
        assertEquals(200, keys("anna", new.token).status.value)
    }

    /** Früher blieb danach die ganze Datenbank bis zum Neustart gesperrt. */
    @Test
    fun zweiterUmzugVonDerselbenNummerScheitertSauber() = serverTest {
        val anna = user("anna")
        val accounts = Accounts(db, clock, NameHash.load(dir))
        val request = RestoreRequest("anna", ByteArray(0), ByteArray(0), anna.engine.authPublicKey(), anna.keys)
        val next = accounts.restore(anna.accountId, request)
        assertNull(runCatching { accounts.restore(anna.accountId, request) }.getOrNull())
        assertEquals(next, accounts.authKey("anna")!!.first)
        assertEquals(1, count("accounts"))
    }

    @Test
    fun gescheiterterAbschlussSperrtDieDatenbankNicht() = serverTest {
        user("anna")
        runCatching {
            db.tx {
                update("PRAGMA defer_foreign_keys = ON")
                update("INSERT INTO one_time_keys VALUES ('niemand', 1, x'00')")
            }
        }
        assertEquals(1, count("accounts"))
    }
}
