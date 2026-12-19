package de.kumpelfunk.server

import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ReceiptKind
import de.kumpelfunk.core.wire.ServerFrame
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals

class CleanupTest {
    @Test
    fun nach30TagenGeloeschtUndAbsenderInformiert() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        connect(anna).apply {
            send(ClientFrame.Send("m1", "bob", bob.accountId, 3, byteArrayOf(1)))
            next()
            close()
        }
        clock.advance(Duration.ofDays(30).minusSeconds(1))
        cleanup(db, clock.instant())
        assertEquals(1, count("envelopes"))

        clock.advance(Duration.ofSeconds(1))
        cleanup(db, clock.instant())
        assertEquals(0, count("envelopes"))
        login(anna, nonce("anna")).let { anna.token = it.read<de.kumpelfunk.core.wire.SessionResponse>().token }
        assertEquals(ServerFrame.Receipt("m1", ReceiptKind.EXPIRED), connect(anna).next())

        clock.advance(Duration.ofDays(30))
        cleanup(db, clock.instant())
        assertEquals(0, count("receipts"))
    }

    @Test
    fun abgelaufeneEinladungenVerschwinden() = serverTest {
        invite()
        clock.advance(Duration.ofDays(8))
        cleanup(db, clock.instant())
        assertEquals(0, count("invites"))
    }
}
