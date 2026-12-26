package de.kumpelfunk.core.wire

import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WireTest {
    private val bytes = byteArrayOf(0, 1, -1, 127, -128)

    @Test
    fun clientFramesUeberstehenHinUndZurueck() {
        val send = ClientFrame.decode(ClientFrame.Send("m1", "bob", "acc", 3, bytes).encode()) as ClientFrame.Send
        assertEquals(listOf("m1", "bob", "acc", 3), listOf(send.id, send.to, send.toAccountId, send.type))
        assertContentEquals(bytes, send.body)
        assertEquals(false, send.quiet)
        val quiet = ClientFrame.Send("m2", "bob", "acc", 3, bytes, quiet = true).encode()
        assertEquals(true, (ClientFrame.decode(quiet) as ClientFrame.Send).quiet)
        val slip = ClientFrame.decode(ClientFrame.Slip("bob", "acc", bytes).encode()) as ClientFrame.Slip
        assertEquals(listOf("bob", "acc"), listOf(slip.to, slip.toAccountId))
        assertContentEquals(bytes, slip.body)
        val others = listOf(
            ClientFrame.Ack("bob", "m1"), ClientFrame.ReceiptAck("m1"), ClientFrame.WantSlips, ClientFrame.DropSlip("acc"),
        )
        for (frame in others) {
            assertEquals(frame, ClientFrame.decode(frame.encode()))
        }
    }

    @Test
    fun serverFramesUeberstehenHinUndZurueck() {
        val deliver = ServerFrame.decode(ServerFrame.Deliver("m1", "anna", "acc", 2, bytes).encode()) as ServerFrame.Deliver
        assertEquals(listOf("m1", "anna", "acc", 2), listOf(deliver.id, deliver.from, deliver.fromAccountId, deliver.type))
        assertContentEquals(bytes, deliver.body)
        val frames = listOf(
            ServerFrame.Accepted("m1"), ServerFrame.Rejected("m1", ErrorCodes.ACCOUNT_CHANGED),
            ServerFrame.Receipt("m1", ReceiptKind.DELIVERED), ServerFrame.Receipt("m2", ReceiptKind.EXPIRED),
            ServerFrame.KeysLow(7), ServerFrame.Drained(pushRegistered = true, slips = true),
        )
        for (frame in frames) assertEquals(frame, ServerFrame.decode(frame.encode()))
    }

    @Test
    fun zettelUeberstehtHinUndZurueck() {
        val slip = ServerFrame.decode(ServerFrame.Slip("anna", "acc", bytes, 5).encode()) as ServerFrame.Slip
        assertEquals(listOf("anna", "acc", 5L), listOf(slip.from, slip.fromAccountId, slip.age))
        assertContentEquals(bytes, slip.body)
        // Ein alter Server meldet nichts von Zetteln.
        assertEquals(ServerFrame.Drained(pushRegistered = false), ServerFrame.decode("""{"t":"drained","pushRegistered":false}"""))
    }

    @Test
    fun unbekannteFramesWerdenUebergangen() {
        assertEquals(ServerFrame.Unknown, ServerFrame.decode("""{"t":"neuerAlsDieApp","x":1}"""))
    }

    @Test
    fun registrierungUeberstehtHinUndZurueck() {
        val request = RegisterRequest(
            "code", "anna", bytes,
            KeyUpload(bytes, 5, SignedKey(1, bytes, bytes), SignedKey(2, bytes, bytes), listOf(OneTimeKey(3, bytes))),
        )
        val json = WireJson.encodeToString(RegisterRequest.serializer(), request)
        val back = WireJson.decodeFromString(RegisterRequest.serializer(), json)
        assertEquals(json, WireJson.encodeToString(RegisterRequest.serializer(), back))
        assertContentEquals(bytes, back.keys.oneTimeKeys.single().publicKey)
    }

    @Test
    fun schluesselpaketOhneEinmalschluessel() {
        val bundle = KeyBundle("acc", bytes, 5, SignedKey(1, bytes, bytes), SignedKey(2, bytes, bytes), null)
        val json = WireJson.encodeToString(KeyBundle.serializer(), bundle)
        assertEquals(null, WireJson.decodeFromString(KeyBundle.serializer(), json).oneTimeKey)
    }

    @Test
    fun kaputteEingabeWirftIllegalArgument() {
        assertFailsWith<IllegalArgumentException> { ClientFrame.decode("{kaputt") }
        assertFailsWith<IllegalArgumentException> {
            ClientFrame.decode("""{"t":"send","id":"a","to":"b","toAccountId":"c","type":1,"body":"%%%"}""")
        }
    }
}
