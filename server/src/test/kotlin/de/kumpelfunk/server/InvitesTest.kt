package de.kumpelfunk.server

import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.ErrorResponse
import de.kumpelfunk.core.wire.InviteCode
import de.kumpelfunk.core.wire.InviteRequest
import de.kumpelfunk.core.wire.InviteResponse
import de.kumpelfunk.core.wire.SessionResponse
import java.time.Duration
import java.time.temporal.ChronoUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class InvitesTest {
    private val week = Duration.ofDays(7)

    private suspend fun ServerTest.ask(user: TestUser, code: String = InviteCode.create()) =
        post("/v1/invites", InviteRequest(code), user.token)

    private fun ServerTest.created() = db.tx { query("SELECT COALESCE(SUM(amount), 0) FROM invite_days") { it.getInt(1) } }.single()

    private val ServerTest.invites get() = Invites(db, clock)

    @Test
    fun eigeneEinladungGiltFuerEinePersonUndSiebenTage() = serverTest {
        val anna = user("anna")
        val code = InviteCode.create()
        val answer = ask(anna, code)
        assertEquals(201, answer.status.value)
        assertEquals(clock.millis() + week.toMillis(), answer.read<InviteResponse>().expiresAt)
        assertEquals(201, register(TestUser("bob"), code).status.value)
        assertEquals(403, register(TestUser("carl"), code).status.value)
        val late = InviteCode.create()
        ask(anna, late)
        clock.advance(week)
        assertEquals(403, register(TestUser("dora"), late).status.value)
    }

    @Test
    fun nachFuenfIstSchlussBisDieErsteSiebenTageHerIst() = serverTest {
        val anna = user("anna")
        val midnight = clock.instant().truncatedTo(ChronoUnit.DAYS)
        repeat(3) { assertEquals(201, ask(anna).status.value) }
        clock.advance(Duration.ofDays(1))
        anna.token = login(anna, nonce("anna")).read<SessionResponse>().token
        repeat(2) { assertEquals(201, ask(anna).status.value) }
        val refused = ask(anna)
        assertEquals(429, refused.status.value)
        assertEquals(ErrorResponse(ErrorCodes.INVITE_LIMIT, midnight.plus(week).toEpochMilli()), refused.read<ErrorResponse>())
        assertEquals(201, ask(user("bob")).status.value)
        clock.now = midnight.plus(week)
        anna.token = login(anna, nonce("anna")).read<SessionResponse>().token
        repeat(3) { assertEquals(201, ask(anna).status.value) }
        assertEquals(429, ask(anna).status.value)
    }

    @Test
    fun wiederholungZaehltNichtDoppelt() = serverTest {
        val anna = user("anna")
        val code = InviteCode.create()
        repeat(3) { assertEquals(201, ask(anna, code).status.value) }
        assertEquals(1, created())
    }

    /** Sonst ließe sich über die Ablaufzeit jeder offene Code seinem Konto zuordnen. */
    @Test
    fun gespeichertWirdNurDerTagNichtDieUhrzeit() = serverTest {
        ask(user("anna"))
        clock.advance(Duration.ofMinutes(83))
        ask(user("bob"))
        val days = db.tx { query("SELECT day FROM invite_days") { it.getLong(1) } }
        val midnight = clock.instant().truncatedTo(ChronoUnit.DAYS).toEpochMilli()
        assertEquals(listOf(midnight, midnight), days)
    }

    @Test
    fun schalterUndKontoOhneGrenze() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        assertTrue(invites.setUnlimited("anna", true))
        assertFalse(invites.setUnlimited("niemand", true))
        repeat(7) { assertEquals(201, ask(anna).status.value) }
        val open = InviteCode.create()
        ask(bob, open)
        invites.setOpen(false)
        val refused = ask(bob)
        assertEquals(403, refused.status.value)
        assertEquals(ErrorCodes.INVITES_OFF, refused.read<ErrorResponse>().code)
        assertEquals(201, ask(anna).status.value)
        // Schon Verteiltes und Codes vom Betreiber gelten weiter.
        assertEquals(201, register(TestUser("carl"), open).status.value)
        assertEquals(201, register(TestUser("dora")).status.value)
        invites.setOpen(true)
        assertEquals(201, ask(bob).status.value)
        invites.setUnlimited("anna", false)
        invites.setOpen(false)
        clock.advance(Duration.ofMinutes(2))
        assertEquals(403, ask(anna).status.value)
    }

    @Test
    fun ohneAnmeldungOderMitSelbstAusgedachtemCodeGehtNichts() = serverTest {
        val anna = user("anna")
        assertEquals(401, post("/v1/invites", InviteRequest(InviteCode.create())).status.value)
        for (code in listOf("", "1", "KUMPEL-AAAA-AAAA", "kumpel-aaaa-aaaa-aaaa", "KUMPEL-OOOO-IIII-LLLL")) {
            assertEquals(400, ask(anna, code).status.value, code)
        }
        assertEquals(0, count("invite_days"))
    }

    @Test
    fun spurenVerschwindenNachSiebenTagenUndMitDemKonto() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        invites.setUnlimited("bob", true)
        ask(anna)
        ask(bob)
        assertEquals(1 to 1, count("invite_days") to count("free_inviters"))
        clock.advance(week)
        cleanup(db, clock.instant())
        assertEquals(0 to 0, count("invite_days") to count("invites"))
        ask(user("carl"))
        val accounts = Accounts(db, clock, NameHash.load(dir))
        accounts.revoke("carl")
        accounts.revoke("bob")
        assertEquals(0 to 0, count("invite_days") to count("free_inviters"))
    }

    @Test
    fun dauerEinladungLaesstSichNichtErsetzen() = serverTest {
        val code = Accounts(db, clock, NameHash.load(dir)).createInvite(uses = 60, days = null)
        ask(user("anna"), code)
        val row = db.tx {
            query("SELECT expires_at, uses_left FROM invites WHERE hash = ?", InviteCode.hash(code)) { it.getObject(1) to it.getInt(2) }
        }.single()
        assertEquals<Pair<Any?, Int>>(null to 60, row)
    }
}
