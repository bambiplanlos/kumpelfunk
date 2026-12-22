package de.kumpelfunk.core.backup

import de.kumpelfunk.core.store.cleanNickname
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class BackupFileTest {
    private val code = BackupCode.create()
    private val chunk = 64 * 1024
    private val header = "KUMPELFUNK-SICHERUNG-1\n".length + 16

    private fun seal(data: ByteArray) =
        ByteArrayOutputStream().also { out -> BackupOutput(out, code).use { it.write(data) } }.toByteArray()

    private fun open(file: ByteArray, with: String = code) = BackupInput(ByteArrayInputStream(file), with).use { it.readBytes() }

    @Test
    fun jedeLaengeKommtGleichZurueck() {
        for (size in listOf(0, 1, chunk - 1, chunk, chunk + 1, 2 * chunk, 3 * chunk + 17)) {
            val data = Random.nextBytes(size)
            assertContentEquals(data, open(seal(data)), "Länge $size")
        }
    }

    @Test
    fun veraenderteDateiFaelltAuf() {
        val block = chunk + 16
        val file = seal(ByteArray(2 * chunk + 5))
        val first = file.copyOfRange(header, header + block)
        val second = file.copyOfRange(header + block, header + 2 * block)
        val head = file.copyOf(header)
        val rest = file.copyOfRange(header + 2 * block, file.size)
        val broken = mapOf(
            "letzter Block fehlt" to file.copyOf(header + 2 * block),
            "vertauscht" to head + second + first + rest,
            "doppelt" to head + first + first + second + rest,
            "angehängt" to file + 1,
            "Salz geändert" to file.copyOf().also { it[header - 1] = (it[header - 1] + 1).toByte() },
            "nur der Kopf" to head,
        )
        for ((what, data) in broken) assertFailsWith<BackupUnreadableException>(what) { open(data) }
        assertFailsWith<BackupUnreadableException> { open(file, BackupCode.create()) }
    }

    @Test
    fun andereDateienWerdenErkannt() {
        for (data in listOf(ByteArray(0), ByteArray(10), Random.nextBytes(500))) assertFailsWith<NotABackupException> { open(data) }
    }

    @Test
    fun codeMitLeerzeichenUndStrichen() {
        assertEquals(30, code.length)
        assertNotEquals(code, BackupCode.create())
        assertEquals(code, BackupCode.normalize(BackupCode.format(code)))
        assertEquals(code, BackupCode.normalize(" " + code.chunked(5).joinToString("-") + "\n"))
        assertNull(BackupCode.normalize(code.drop(1)))
        assertNull(BackupCode.normalize(code.drop(1) + "x"))
        assertNull(BackupCode.normalize(code.drop(1) + "٣"))
    }

    @Test
    fun eigeneNamenOhneVersteckteZeichen() {
        assertEquals("Thomas Arbeit", cleanNickname("  Thomas\n Arbeit\u202E ".replace("\n", "")))
        assertNull(cleanNickname(" \u200B\u202E "))
        assertEquals(40, cleanNickname("x".repeat(60))!!.length)
        assertEquals("x".repeat(39), cleanNickname("x".repeat(39) + "😁"))
    }
}
