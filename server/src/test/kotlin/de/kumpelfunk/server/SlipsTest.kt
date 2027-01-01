package de.kumpelfunk.server

import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.PushTokenRequest
import de.kumpelfunk.core.wire.RegisterResponse
import de.kumpelfunk.core.wire.RestoreRequest
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.WireJson
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Test
import java.sql.DriverManager
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SlipsTest {
    private fun slip(to: TestUser, body: ByteArray = byteArrayOf(1), account: String = to.accountId) =
        ClientFrame.Slip(to.name, account, body)

    private fun message(id: String, to: TestUser, quiet: Boolean = false) =
        ClientFrame.Send(id, to.name, to.accountId, 3, byteArrayOf(1), quiet)

    private suspend fun TestSocket.nextSlip() = assertIs<ServerFrame.Slip>(next())

    /** Auf Zettel kommt nie eine Antwort. Erst die auf einen Frame danach zeigt, dass der Server sie verarbeitet hat. */
    private suspend fun TestSocket.sync() {
        send(ClientFrame.Send("sync", "niemand", "x", 3, byteArrayOf()))
        assertEquals(ServerFrame.Rejected("sync", ErrorCodes.UNKNOWN_USER), next())
    }

    private suspend fun TestSocket.wantNothing() {
        send(ClientFrame.WantSlips)
        assertSilent()
    }

    @Test
    fun neuesterZettelErsetztDenAlten() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val eve = user("eve")
        val a = connect(anna)
        a.send(slip(bob, byteArrayOf(1))); a.send(slip(bob, byteArrayOf(2))); a.sync()
        connect(eve).apply { send(slip(bob, byteArrayOf(3))); sync() }
        val b = connect(bob)
        b.send(ClientFrame.WantSlips)
        val slips = List(2) { b.nextSlip() }.associateBy { it.from }
        assertContentEquals(byteArrayOf(2), slips.getValue("anna").body)
        assertEquals(anna.accountId, slips.getValue("anna").fromAccountId)
        assertContentEquals(byteArrayOf(3), slips.getValue("eve").body)
        b.assertSilent()
    }

    @Test
    fun zettelErstNachWunsch() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        val b = connect(bob)
        a.send(slip(bob)); a.sync()
        b.assertSilent()
        // Eine Verbindung ohne Wunsch verbraucht nichts.
        connect(bob).assertSilent()
        val again = connect(bob)
        again.send(ClientFrame.WantSlips)
        assertEquals("anna", again.nextSlip().from)
        // Solange die Verbindung offen ist, kommt jeder weitere sofort.
        a.send(slip(bob, byteArrayOf(9)))
        assertContentEquals(byteArrayOf(9), again.nextSlip().body)
    }

    @Test
    fun zettelTraegtLiegezeit() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val b = connect(bob)
        connect(anna).apply { send(slip(bob)); sync() }
        clock.advance(Duration.ofHours(1))
        b.send(ClientFrame.WantSlips)
        assertEquals(3_600_000, b.nextSlip().age)
    }

    @Test
    fun zettelVerfaelltNach24Stunden() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val eve = user("eve")
        val b = connect(bob)
        connect(anna).apply { send(slip(bob)); sync() }
        clock.advance(Duration.ofSeconds(1))
        connect(eve).apply { send(slip(bob)); sync() }
        clock.advance(Duration.ofHours(24).minusSeconds(1))
        b.send(ClientFrame.WantSlips)
        assertEquals("eve", b.nextSlip().from)
        b.assertSilent()
    }

    @Test
    fun zettelKommtNurEinmal() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        connect(anna).apply { send(slip(bob)); sync() }
        connect(bob).apply { send(ClientFrame.WantSlips); nextSlip(); close() }
        connect(bob).wantNothing()
    }

    @Test
    fun blockierterZettelVerschwindetStill() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        val b = connect(bob)
        a.send(slip(bob)); a.sync()
        b.send(slip(anna)); b.sync()
        assertEquals(204, http.put("/v1/blocks/anna") { bearerAuth(bob.token) }.status.value)
        a.wantNothing()
        b.wantNothing()
        // Beide Richtungen, neue Zettel: keine Antwort, und die Verbindung bleibt.
        a.send(slip(bob)); a.sync(); a.assertSilent()
        b.send(slip(anna)); b.sync(); b.assertSilent()
        http.delete("/v1/blocks/anna") { bearerAuth(bob.token) }
        connect(anna).wantNothing()
        connect(bob).wantNothing()
    }

    @Test
    fun unbekanntesKontoBekommtKeineAntwort() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        a.send(slip(TestUser("niemand")))
        a.send(slip(bob, account = "alt"))
        a.send(ClientFrame.DropSlip("alt"))
        a.sync()
        a.assertSilent()
        connect(bob).wantNothing()
    }

    @Test
    fun zuGrosserZettelTrenntNicht() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        a.send(slip(bob, ByteArray(128) { 1 })); a.send(slip(bob, ByteArray(129))); a.sync()
        val b = connect(bob)
        b.send(ClientFrame.WantSlips)
        assertEquals(128, b.nextSlip().body.size)
        b.assertSilent()
    }

    @Test
    fun zurueckgenommenerZettelKommtNicht() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val eve = user("eve")
        val a = connect(anna)
        a.send(slip(bob)); a.send(slip(eve)); a.send(ClientFrame.DropSlip(bob.accountId)); a.sync()
        connect(bob).wantNothing()
        connect(eve).apply { send(ClientFrame.WantSlips); assertEquals("anna", nextSlip().from) }
    }

    @Test
    fun kontoloeschungLoeschtZettel() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val eve = user("eve")
        val a = connect(anna)
        a.send(slip(bob)); a.sync()
        connect(eve).apply { send(slip(anna)); sync() }
        assertEquals(204, http.delete("/v1/account") { bearerAuth(anna.token) }.status.value)
        connect(bob).wantNothing()
        assertEquals(0, slips.take(anna.accountId).size)
    }

    @Test
    fun umzugLoeschtZettel() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val eve = user("eve")
        connect(anna).apply { send(slip(bob)); sync() }
        connect(eve).apply { send(slip(anna)); sync() }
        val old = anna.accountId
        val nonce = nonce("anna")
        val signature = anna.engine.signRestore("anna", nonce)
        // Ein neuer Anmeldeschlüssel, sonst hielte der Server es für die Wiederholung eines gelungenen Umzugs.
        val moved = TestUser("anna")
        val next = post(
            "/v1/account/restore",
            RestoreRequest("anna", nonce, signature, moved.engine.authPublicKey(), anna.keys),
        ).read<RegisterResponse>().accountId
        connect(bob).wantNothing()
        assertEquals(0, slips.take(old).size)
        assertEquals(0, slips.take(next).size)
    }

    /** So löscht der Betreiber: in einem eigenen Prozess, der an die Zettel des Servers nicht herankommt. */
    private fun ServerTest.operator() = Accounts(db, clock, NameHash.load(dir))

    @Test
    fun zettelEinesVomBetreiberGeloeschtenKontosKommtNicht() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val (eve, uwe) = user("eve") to user("uwe")
        for (sender in listOf(anna, eve, uwe)) connect(sender).apply { send(slip(bob)); sync() }
        operator().revoke("anna")
        operator().deleteOwn(eve.accountId)
        val b = connect(bob)
        b.send(ClientFrame.WantSlips)
        assertEquals("uwe", b.nextSlip().from)
        b.assertSilent()
    }

    @Test
    fun aufraeumenLoeschtZettelGeloeschterKonten() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val eve = user("eve")
        connect(anna).apply { send(slip(bob)); sync() }
        connect(bob).apply { send(slip(anna)); sync() }
        connect(eve).apply { send(slip(bob)); sync() }
        operator().revoke("anna")
        Accounts(db, clock, NameHash.load(dir), slips).forgetGoneSlips()
        assertEquals(emptyList(), slips.take(anna.accountId))
        assertEquals(listOf("eve"), slips.take(bob.accountId).map { it.from })
    }

    @Test
    fun sperrenImServerLoeschtZettel() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        connect(anna).apply { send(slip(bob)); sync() }
        connect(bob).apply { send(slip(anna)); sync() }
        Accounts(db, clock, NameHash.load(dir), slips).revoke("anna")
        assertEquals(emptyList(), slips.take(anna.accountId))
        assertEquals(emptyList(), slips.take(bob.accountId))
    }

    /** Legt Umschläge und Zettel ab, ohne die wartende Verbindung zu wecken, das tut erst der nächste Frame. */
    private suspend fun ServerTest.backlog(block: Boolean): TestSocket {
        val (anna, bob) = user("anna") to user("bob")
        val b = connect(bob)
        b.wantNothing()
        db.tx {
            repeat(120) {
                update(
                    "INSERT INTO envelopes (id, from_account, from_user, to_account, type, body, created_at) " +
                        "VALUES (?, ?, 'anna', ?, 3, x'01', ?)", "m$it", anna.accountId, bob.accountId, clock.millis(),
                )
            }
            // Blockiert, nachdem der Zettel schon abgeholt wurde: an den Zetteln im Speicher vorbei.
            if (block) update("INSERT INTO blocks VALUES (?, ?)", anna.accountId, bob.accountId)
        }
        slips.put(anna.accountId, "anna", bob.accountId, byteArrayOf(1))
        connect(anna).send(message("letzte", bob))
        return b
    }

    @Test
    fun zettelUeberholtKeineUmschlaege() = serverTest {
        val b = backlog(block = false)
        val frames = List(122) { b.next() }
        assertEquals(121, frames.take(121).count { it is ServerFrame.Deliver })
        assertIs<ServerFrame.Slip>(frames.last())
    }

    @Test
    fun blockierenWaehrendDesRueckstandsHaeltDenZettelAuf() = serverTest {
        val b = backlog(block = true)
        // Anna hat blockiert: Ihr letzter Umschlag kommt noch an, der Zettel nicht.
        repeat(121) { assertIs<ServerFrame.Deliver>(b.next()) }
        b.assertSilent()
    }

    /**
     * Wie [backlog], aber [meanwhile] läuft, während der Server den zweiten Stapel Umschläge liest: Er liest die Uhr
     * einmal je Umschlag. Geliefert wird, was nach den 120 Umschlägen noch kommt.
     */
    private suspend fun ServerTest.duringBacklog(meanwhile: (from: String, to: String) -> Unit): TestSocket {
        val (anna, bob) = user("anna") to user("bob")
        val b = connect(bob)
        b.wantNothing()
        db.tx {
            repeat(120) {
                update(
                    "INSERT INTO envelopes (id, from_account, from_user, to_account, type, body, created_at) " +
                        "VALUES (?, ?, 'anna', ?, 3, x'01', ?)", "m$it", anna.accountId, bob.accountId, clock.millis(),
                )
            }
        }
        slips.put(anna.accountId, "anna", bob.accountId, byteArrayOf(1))
        var reads = 0
        clock.onRead = { if (++reads == 60) meanwhile(anna.accountId, bob.accountId) }
        // Weckt die Verbindung und liest die Uhr selbst nur einmal, für die Grenze je Minute.
        b.send(ClientFrame.WantSlips)
        repeat(120) { assertIs<ServerFrame.Deliver>(b.next()) }
        return b
    }

    @Test
    fun zurueckgenommenWaehrendDesRueckstands() = serverTest {
        duringBacklog { from, to -> slips.drop(from, to) }.assertSilent()
    }

    @Test
    fun liegezeitZaehltDenRueckstandMit() = serverTest {
        val b = duringBacklog { _, _ -> clock.advance(Duration.ofHours(1)) }
        assertEquals(3_600_000, b.nextSlip().age)
    }

    @Test
    fun verfaelltWaehrendDesRueckstands() = serverTest {
        duringBacklog { _, _ -> clock.advance(Duration.ofHours(24)) }.assertSilent()
    }

    @Test
    fun waehrendDesRueckstandsErsetztKommtEinmalNeu() = serverTest {
        val b = duringBacklog { from, to -> slips.put(from, "anna", to, byteArrayOf(2)) }
        assertContentEquals(byteArrayOf(2), b.nextSlip().body)
        b.assertSilent()
    }

    @Test
    fun zettelStehtNieInDerDatenbank() = serverTest {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        val b = connect(bob)
        a.sync()
        fun rows() = db.tx {
            query("SELECT name FROM sqlite_master WHERE type = 'table'") { it.getString(1) }
                .associateWith { table -> query("SELECT count(*) FROM $table") { it.getInt(1) }.single() }
        }
        fun changes() = db.tx { query("SELECT total_changes()") { it.getInt(1) }.single() }
        val (before, changed) = rows() to changes()
        b.send(ClientFrame.WantSlips)
        a.send(slip(bob))
        b.nextSlip()
        a.send(slip(bob)); a.send(ClientFrame.DropSlip(bob.accountId)); a.sync()
        assertEquals(before, rows())
        assertEquals(changed, changes())
    }

    @Test
    fun zuVieleZettelWerdenStillVerworfen() {
        serverTest(Limits(slipsPerMinute = 2)) {
            val (anna, bob) = user("anna") to user("bob")
            val eve = user("eve")
            val uwe = user("uwe")
            val a = connect(anna)
            a.send(slip(bob)); a.send(slip(eve)); a.send(slip(uwe)); a.sync()
            connect(uwe).wantNothing()
            connect(eve).apply { send(ClientFrame.WantSlips); nextSlip() }
        }
    }

    /** Die App hält eine Rücknahme für angekommen, sobald irgendetwas beantwortet wird, das danach hinausging. */
    @Test
    fun zuVieleRuecknahmenTrennenOhneAntwort() = serverTest(Limits(slipDropsPerMinute = 2)) {
        val (anna, bob) = user("anna") to user("bob")
        val a = connect(anna)
        a.send(slip(bob)); a.sync()
        repeat(2) { a.send(ClientFrame.DropSlip("alt")) }
        a.sync()
        a.send(ClientFrame.DropSlip(bob.accountId))
        // Ist die Leitung schon zu, scheitert das Senden, auch das ist keine Antwort.
        runCatching { a.send(ClientFrame.Send("nachfrage", "", "", 0, byteArrayOf(), quiet = true)) }
        a.awaitClosed()
        a.assertSilent()
        // Auch eine neue Verbindung hilft vor Ablauf der Minute nicht.
        connect(anna).apply { send(ClientFrame.DropSlip(bob.accountId)); awaitClosed() }
        assertEquals(setOf(anna.accountId, bob.accountId), slips.accounts())
        clock.advance(Duration.ofMinutes(1))
        connect(anna).apply { send(ClientFrame.DropSlip(bob.accountId)); sync() }
        assertEquals(emptySet(), slips.accounts())
    }

    /** Stilles Übergehen ginge nicht: Die App fragt je Verbindung nur einmal und bekäme dann gar keine Zettel. */
    @Test
    fun zuVieleNachfragenNachZettelnTrennen() = serverTest(Limits(slipRequestsPerMinute = 2)) {
        val (anna, bob) = user("anna") to user("bob")
        connect(anna).apply { send(slip(bob)); sync() }
        val b = connect(bob)
        b.send(ClientFrame.WantSlips)
        b.nextSlip()
        repeat(2) { b.send(ClientFrame.WantSlips) }
        b.awaitClosed()
        // Andere Konten merken nichts, und nach einer Minute geht es weiter.
        connect(anna).apply { send(ClientFrame.WantSlips); send(slip(bob)); sync() }
        clock.advance(Duration.ofMinutes(1))
        connect(bob).apply { send(ClientFrame.WantSlips); assertEquals("anna", nextSlip().from) }
    }

    @Test
    fun ruecknahmenNachfragenUndZettelZaehlenGetrennt() =
        serverTest(Limits(slipsPerMinute = 1, slipDropsPerMinute = 1, slipRequestsPerMinute = 1)) {
            val (anna, bob) = user("anna") to user("bob")
            val a = connect(anna)
            a.send(ClientFrame.DropSlip(bob.accountId)); a.send(ClientFrame.WantSlips); a.send(slip(bob)); a.sync()
            assertEquals(setOf(anna.accountId, bob.accountId), slips.accounts())
        }

    /** Ausschalten mit 500 Kontakten, und das Netz reißt gleich danach noch viermal ab. */
    @Test
    fun ausschaltenMitVielenKontaktenBleibtWeitUnterDerGrenze() = serverTest {
        val anna = user("anna")
        repeat(5) {
            val a = connect(anna)
            a.send(ClientFrame.WantSlips)
            repeat(500) { a.send(ClientFrame.DropSlip("konto-$it")) }
            a.sync()
            a.close()
        }
        val limits = Limits()
        assertTrue(5 * 500 * 4 <= limits.slipDropsPerMinute)
        // Schneller als jede Sekunde verbindet sich kein Handy neu.
        assertTrue(60 * 4 <= limits.slipRequestsPerMinute)
    }

    @Test
    fun wartendeZettelSindBegrenzt() {
        val clock = TestClock()
        val slips = Slips(clock, Limits(waitingSlipsPerRecipient = 2, waitingSlips = 3))
        fun put(from: String, to: String, value: Int = 1) = slips.put(from, from, to, byteArrayOf(value.toByte()))
        put("anna", "bob"); put("uwe", "bob"); put("eve", "bob")
        put("anna", "eve"); put("uwe", "eve")
        // Ein Ersatz braucht keinen neuen Platz.
        put("anna", "bob", 7)
        val bob = slips.take("bob")
        assertEquals(listOf("anna", "uwe"), bob.map { it.from }.sorted())
        assertContentEquals(byteArrayOf(7), bob.single { it.from == "anna" }.body)
        assertEquals(listOf("anna"), slips.take("eve").map { it.from })
        // Abholen, Zurücknehmen und Verfallen geben Plätze wieder frei.
        put("anna", "bob"); put("uwe", "bob"); put("anna", "eve")
        slips.drop("anna", "bob")
        put("eve", "uwe")
        clock.advance(Duration.ofHours(24))
        slips.purge()
        put("anna", "bob"); put("uwe", "bob"); put("anna", "eve")
        assertEquals(2, slips.take("bob").size)
        assertEquals(1, slips.take("eve").size)
    }

    private fun pushed(block: suspend ServerTest.(List<String>) -> Unit) {
        val tokens = CopyOnWriteArrayList<String>()
        serverTest(
            push = PushSender { tokens += it; PushResult.OK },
            timings = PushTimings(intervalMillis = 100, ackGraceMillis = 100, retryMillis = 100),
        ) { block(tokens) }
    }

    private suspend fun ServerTest.token(user: TestUser) = http.put("/v1/push-token") {
        bearerAuth(user.token)
        setBody(WireJson.encodeToString(PushTokenRequest.serializer(), PushTokenRequest(user.name)))
    }

    private suspend fun pause() = withContext(Dispatchers.Default) { delay(400) }

    @Test
    fun leiserUmschlagWecktNicht() = pushed { tokens ->
        val (anna, bob) = user("anna") to user("bob")
        token(bob)
        val a = connect(anna)
        a.send(message("m1", bob, quiet = true)); a.next()
        pause()
        push.remind()
        pause()
        assertEquals(emptyList(), tokens.toList())
        // Zugestellt wird er trotzdem.
        assertEquals("m1", assertIs<ServerFrame.Deliver>(connect(bob).next()).id)
    }

    @Test
    fun lauterNebenLeisemWeckt() = pushed { tokens ->
        val (anna, bob) = user("anna") to user("bob")
        token(bob)
        val a = connect(anna)
        a.send(message("m1", bob, quiet = true)); a.next()
        a.send(message("m2", bob)); a.next()
        pause()
        assertEquals(listOf("bob"), tokens.toList())
        push.remind()
        pause()
        assertEquals(listOf("bob", "bob"), tokens.toList())
    }

    @Test
    fun alteDatenbankBekommtDieSpalte() {
        val dir = createTempDirectory("kumpelfunk-alt")
        try {
            val file = dir.resolve("kumpelfunk.db")
            val insert = "INSERT INTO envelopes (id, from_account, from_user, to_account, type, body, created_at) " +
                "VALUES (?, 'a', 'anna', 'b', 3, x'01', 0)"
            DriverManager.getConnection("jdbc:sqlite:$file").use { connection ->
                connection.createStatement().use {
                    // Die Tabellen wie vor 1.18.
                    it.execute(
                        """CREATE TABLE accounts (
                            username TEXT PRIMARY KEY, account_id TEXT NOT NULL UNIQUE, auth_key BLOB NOT NULL,
                            identity_key BLOB NOT NULL, registration_id INTEGER NOT NULL,
                            signed_id INTEGER NOT NULL, signed_key BLOB NOT NULL, signed_signature BLOB NOT NULL,
                            kyber_id INTEGER NOT NULL, kyber_key BLOB NOT NULL, kyber_signature BLOB NOT NULL)""",
                    )
                    it.execute(
                        """CREATE TABLE envelopes (
                            seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL,
                            from_account TEXT NOT NULL, from_user TEXT NOT NULL,
                            to_account TEXT NOT NULL REFERENCES accounts(account_id) ON DELETE CASCADE,
                            type INTEGER NOT NULL, body BLOB NOT NULL, created_at INTEGER NOT NULL,
                            UNIQUE (from_account, id))""",
                    )
                    for ((name, id) in listOf("anna" to "a", "bob" to "b")) {
                        it.execute("INSERT INTO accounts VALUES ('$name', '$id', x'01', x'01', 1, 1, x'01', x'01', 1, x'01', x'01')")
                    }
                    it.execute(insert.replace("?", "'vorher'"))
                }
            }
            repeat(2) { Database(file).close() }
            Database(file).use { db ->
                // So schreibt auch ein zurückgespielter alter Server.
                db.tx { update(insert, "nachher") }
                assertEquals(listOf(0, 0), db.tx { query("SELECT quiet FROM envelopes") { it.getInt(1) } })
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Serializable
    private class OldDrained(val pushRegistered: Boolean)

    @Test
    fun alterClientVertraegtDrained() = serverTest {
        val bob = user("bob")
        val drained = connect(bob).nextRaw()
        assertEquals(ServerFrame.Drained(pushRegistered = false, slips = true, moments = true, clips = true), drained)
        assertEquals(false, WireJson.decodeFromString(OldDrained.serializer(), drained.encode()).pushRegistered)
    }
}
