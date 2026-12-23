package de.kumpelfunk.core.media

import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Mp4CleanerTest {
    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { all, part -> all + part }
        return ByteBuffer.allocate(8).putInt(8 + body.size).put(type.toByteArray(Charsets.ISO_8859_1)).array() + body
    }

    private fun long(type: String, body: ByteArray) =
        ByteBuffer.allocate(16).putInt(1).put(type.toByteArray()).putLong(16L + body.size).array() + body

    private val time = "ZEIT".toByteArray()
    private val media = ByteArray(40) { (it + 1).toByte() }

    private fun header(type: String, version: Int = 0) =
        box(type, byteArrayOf(version.toByte(), 0, 0, 0), time, time, if (version == 1) time + time else ByteArray(0), ByteArray(80) { 7 })

    private fun handler(kind: String) = box("hdlr", ByteArray(8), kind.toByteArray(), ByteArray(12), "HANDYNAME".toByteArray())

    private fun track(kind: String, version: Int = 0) = box(
        "trak", header("tkhd", version), box("udta", "GEHEIM".toByteArray()),
        box("mdia", header("mdhd", version), handler(kind), box("minf", box("stbl", ByteArray(20) { 9 }))),
    )

    private fun video(vararg extra: ByteArray, version: Int = 0) = box("ftyp", "isom".toByteArray()) +
        box("moov", header("mvhd", version), track("vide", version), track("soun", version), box("udta", box("\u00a9xyz", "+51.5+007.0/GEHEIM".toByteArray())),
            box("meta", "GEHEIM-MODELL".toByteArray())) +
        extra.fold(ByteArray(0)) { all, part -> all + part } + box("mdat", media)

    private fun ByteArray.has(text: String) = String(this, Charsets.ISO_8859_1).contains(text)

    @Test
    fun ortGeraetUndZeitenVerschwinden() {
        for (version in 0..1) {
            val before = video(box("uuid", "GEHEIM".toByteArray()), box("neu!", "GEHEIM".toByteArray()), long("meta", "GEHEIM".toByteArray()), version = version)
            for (secret in listOf("GEHEIM", "ZEIT", "HANDYNAME", "+51.5")) assertTrue(before.has(secret))
            val after = Mp4Cleaner.clean(before)
            for (secret in listOf("GEHEIM", "ZEIT", "HANDYNAME", "+51.5", "udta", "meta", "uuid", "xyz")) assertFalse(after.has(secret), secret)
        }
    }

    @Test
    fun bildUndTonBleibenAnIhrerStelle() {
        val before = video()
        val after = Mp4Cleaner.clean(before)
        assertEquals(before.size, after.size)
        assertContentEquals(media, after.copyOfRange(after.size - media.size, after.size))
        assertTrue(after.has(String(ByteArray(20) { 9 })))
        assertContentEquals(after, Mp4Cleaner.clean(after))
    }

    @Test
    fun wasSichNichtSicherLesenLaesstWirdAbgelehnt() {
        val good = video()
        val bad = listOf(
            ByteArray(0), "kein Video".toByteArray(), good.copyOf(good.size - 1), good + byteArrayOf(1, 2, 3),
            good + ByteBuffer.allocate(16).putInt(1).put("free".toByteArray()).putLong(-1).array(),
            box("ftyp") + box("mdat", media), good + box("moof"),
            box("moov", header("mvhd"), track("vide"), track("meta")) + box("mdat", media),
            box("moov", header("mvhd"), track("soun")) + box("mdat", media),
            box("moov", header("mvhd", 2), track("vide")) + box("mdat", media),
        )
        for (data in bad) assertFailsWith<UncleanVideoException> { Mp4Cleaner.clean(data) }
    }
}
