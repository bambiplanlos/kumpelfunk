package de.kumpelfunk.core.status

import de.kumpelfunk.core.backup.BackupCode
import de.kumpelfunk.core.backup.BackupInput
import de.kumpelfunk.core.backup.Backups
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StatusSlipTest {
    private val key = ByteArray(32) { it.toByte() }
    private val slip = StatusSlip(StatusKind.QUIET, 4711, 480)

    private fun open(body: ByteArray, with: ByteArray = key, from: String = "anna", to: String = "bob") =
        StatusSlip.open(body, with, from, to)

    /** Baut Zettel mit beliebigem Klartext, die [StatusSlip.seal] nie erzeugt. */
    private fun forge(plain: ByteArray): ByteArray {
        val nonce = ByteArray(12) { 7 }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD("kumpelfunk-status-1|anna|bob".toByteArray())
        return nonce + cipher.doFinal(plain)
    }

    private fun plain(version: Int = 1, kind: Int = 0, number: Long = 5, minutes: Int = 5) =
        ByteBuffer.allocate(32).put(version.toByte()).put(kind.toByte()).putLong(number).putInt(minutes).array()

    @Test
    fun zettelIstImmerGleichLang() {
        for (kind in StatusKind.entries) for ((number, minutes) in listOf(0L to 0, Long.MAX_VALUE to Int.MAX_VALUE)) {
            val original = StatusSlip(kind, number, minutes)
            val body = original.seal(key, "anna", "bob")
            assertEquals(60, body.size)
            assertEquals(original, open(body))
        }
        // Frischer Nonce: Gleicher Inhalt sieht jedes Mal anders aus.
        assertFalse(slip.seal(key, "anna", "bob").contentEquals(slip.seal(key, "anna", "bob")))
    }

    @Test
    fun falscherSchluesselOderNameOeffnetNicht() {
        val body = slip.seal(key, "anna", "bob")
        assertNull(open(body, with = ByteArray(32)))
        for (size in listOf(0, 16, 31, 33)) assertNull(open(body, with = key.copyOf(size)))
        assertNull(open(body, from = "eve"))
        assertNull(open(body, to = "eve"))
        assertNull(open(body, from = "bob", to = "anna"))
    }

    @Test
    fun veraenderterZettelOeffnetNicht() {
        val body = slip.seal(key, "anna", "bob")
        for (i in body.indices) {
            val changed = body.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull(open(changed), "Byte $i")
        }
        for (size in listOf(0, 11, 12, 59, 61)) assertNull(open(body.copyOf(size)), "Länge $size")
    }

    @Test
    fun unbekannteFassungOderArtIstNull() {
        // Zur Gegenprobe öffnet der selbst gebaute Zettel.
        assertEquals(StatusSlip(StatusKind.ONLINE, 5, 5), open(forge(plain())))
        assertNull(open(forge(plain(version = 0))))
        assertNull(open(forge(plain(version = 2))))
        assertNull(open(forge(plain(kind = StatusKind.entries.size))))
        assertNull(open(forge(plain(kind = 255))))
        assertNull(open(forge(plain(minutes = -1))))
        for (i in 14 until 32) assertNull(open(forge(plain().also { it[i] = 1 })), "Rest $i")
        // Richtig verschlüsselt, aber nicht 32 Byte lang.
        assertNull(open(forge(plain().copyOf(31))))
        assertNull(open(forge(plain().copyOf(33))))
    }

    @Test
    fun unsinnWirdNichtVersiegelt() {
        assertFailsWith<IllegalArgumentException> { StatusSlip(StatusKind.AWAY, 1, -1).seal(key, "anna", "bob") }
        assertFailsWith<IllegalArgumentException> { slip.seal(ByteArray(16), "anna", "bob") }
    }

    private class Phone {
        val clock: Clock = Clock.fixed(Instant.ofEpochMilli(1_000_000), ZoneOffset.UTC)
        val store = InMemoryKumpelfunkStore()
        private val crypto = SignalCryptoEngine(store, clock)
        val backups = Backups(store, crypto, InMemoryImageFiles(), clock)
        fun register() {
            crypto.createAccountKeys(clock.millis())
            store.saveAccount("anna", "acc")
        }
    }

    private fun keys(name: String) =
        StatusKeys(name, ByteArray(32) { 0x5A }, 815, ByteArray(32) { 0x33 }, 4242, "konto-$name")

    private fun content(file: ByteArray, code: String) = BackupInput(ByteArrayInputStream(file), code).readBytes()

    @Test
    fun sicherungEnthaeltKeinenStatus() {
        val anna = Phone().apply { register() }
        anna.store.saveContact(Contact("bob"))
        val code = BackupCode.create()
        fun backup() = ByteArrayOutputStream().also { anna.backups.write(it, code) }.toByteArray()

        val without = content(backup(), code)
        anna.store.saveStatusSharing(true)
        anna.store.saveStatusKeys(keys("bob"))
        anna.store.saveStatusKeys(keys("uwe"))
        val file = backup()
        // Byte für Byte derselbe Inhalt: Weder Schlüssel noch Schalter stecken darin, in keiner Schreibweise.
        assertContentEquals(without, content(file, code))

        // Auch wenn auf dem Zielhandy schon etwas lag.
        val phone = Phone()
        phone.store.saveStatusSharing(true)
        phone.store.saveStatusKeys(keys("eve"))
        phone.backups.restore(ByteArrayInputStream(file), code)
        assertNotNull(phone.store.contact("bob"))
        assertFalse(phone.store.statusSharing())
        assertTrue(phone.store.allStatusKeys().isEmpty())
    }

    @Test
    fun statusBleibtBeimKontaktUndVerschwindetBeimZuruecksetzen() {
        val anna = Phone().apply { register() }
        val store = anna.store
        assertFalse(store.statusSharing())
        assertNull(store.statusKeys("bob"))
        store.saveStatusSharing(true)
        store.saveContact(Contact("bob"))
        store.saveStatusKeys(keys("bob"))
        store.saveStatusKeys(StatusKeys("uwe", null, 0, null, 0, null))
        store.saveContact(Contact("bob", blocked = true))
        assertTrue(store.statusSharing())
        assertContentEquals(ByteArray(32) { 0x5A }, store.statusKeys("bob")!!.own)
        store.deleteStatusKeys("bob")
        assertEquals(listOf("uwe"), store.allStatusKeys().map { it.username })
        assertFailsWith<IllegalStateException> {
            store.transaction { store.saveStatusKeys(keys("eve")); error("Abbruch") }
        }
        assertNull(store.statusKeys("eve"))

        // Ein neues Konto über alten Chats teilt nichts und kennt keine alten Schlüssel.
        anna.register()
        assertFalse(store.statusSharing())
        assertTrue(store.allStatusKeys().isEmpty())

        store.saveStatusSharing(true)
        store.saveStatusKeys(keys("bob"))
        store.wipe()
        assertFalse(store.statusSharing())
        assertTrue(store.allStatusKeys().isEmpty())
    }
}
