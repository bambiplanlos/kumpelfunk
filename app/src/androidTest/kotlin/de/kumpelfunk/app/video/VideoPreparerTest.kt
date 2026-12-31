package de.kumpelfunk.app.video

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.media.Mp4Cleaner
import java.io.File
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test

class VideoPreparerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preparer = VideoPreparer(context)
    private val file = File(context.cacheDir, "test-video.mp4")
    private val cleaned = File(context.cacheDir, "test-video-clean.mp4")

    @After
    fun after() { file.delete(); cleaned.delete() }

    private fun <T> read(file: File, block: MediaMetadataRetriever.() -> T): T {
        val retriever = MediaMetadataRetriever()
        try { retriever.setDataSource(file.path); return retriever.block() } finally { retriever.release() }
    }

    private fun MediaMetadataRetriever.location() = extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
    private fun MediaMetadataRetriever.year() = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.take(4)
    private fun File.has(text: String) = String(readBytes(), Charsets.ISO_8859_1).contains(text)
    private fun prepare(from: Int, to: Int) = runBlocking { preparer.prepare(Uri.fromFile(file), from, to) }

    @Test
    fun ortZeitUndGeraetSindNachherWeg() {
        writeTestVideo(file, turned = 90)
        assertNotNull(read(file) { location() })
        assertTrue(read(file) { year() }!!.toInt() >= 2024)
        assertTrue(file.has(SECRET_DEVICE))
        val result = prepare(0, 3_000)
        cleaned.writeBytes(Mp4Cleaner.clean(result.mp4))
        assertNull(read(cleaned) { location() })
        assertTrue(read(cleaned) { year() }.let { it == null || it.toInt() <= 1970 }, "Zeit steht noch drin")
        for (secret in listOf(SECRET_DEVICE, "+51.5", "com.android", "udta", "meta", "©xyz")) assertFalse(cleaned.has(secret), secret)
        // Es ist noch ein vollständiges Video, und es steht richtig herum.
        assertEquals(240 to 320, result.width to result.height)
        assertTrue(abs(result.durationMillis - 3_000) < 300, "Dauer ${result.durationMillis}")
        assertEquals("yes", read(cleaned) { extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) })
        assertNotNull(read(cleaned) { getFrameAtTime(1_000_000) })
        assertTrue(result.preview.size <= KumpelfunkClient.MAX_PREVIEW)
        val preview = BitmapFactory.decodeByteArray(result.preview, 0, result.preview.size)
        assertTrue(preview.height > preview.width)
        assertEquals(0, VideoPreparer.folder(context).list()!!.size, "Zwischendatei liegt noch da")
    }

    @Test
    fun grossesVideoWirdKleinerUndGekuerzt() {
        writeTestVideo(file, 1920, 1080)
        val result = prepare(1_000, 2_000)
        assertEquals(1280 to 720, result.width to result.height)
        assertTrue(abs(result.durationMillis - 1_000) < 250, "Dauer ${result.durationMillis}")
    }

    @Test
    fun keinVideoErgibtFehlerUndKeineReste() {
        file.writeText("kein Video")
        assertFailsWith<InvalidVideoException> { prepare(0, 1_000) }
        file.delete()
        assertFailsWith<InvalidVideoException> { prepare(0, 1_000) }
        assertEquals(0, VideoPreparer.folder(context).list()!!.size)
    }

    @Test
    fun ausschnittBleibtHoechstensZweiMinuten() {
        val sender = VideoSender()
        fun part() = sender.draft.value!!.let { it.from to it.to }
        sender.draft.value = VideoSender.Draft(Uri.EMPTY, 300_000, 0, 120_000)
        sender.select(0, 200_000)
        assertEquals(80_000 to 200_000, part())
        sender.select(10_000, 200_000)
        assertEquals(10_000 to 130_000, part())
        sender.select(50_000, 130_000)
        assertEquals(50_000 to 130_000, part())
        sender.select(50_000, 50_000)
        assertEquals(50_000 to 50_001, part())
    }

    /** Jemand kommt nach langer Zeit zur offenen Vorschau zurück. */
    @Test
    fun offeneAufnahmeBleibtAuchNachStunden() {
        val film = File(VideoPreparer.folder(context), "offen.mp4").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 2 * 3_600_000) }
        VideoPreparer.inUse += film
        try {
            VideoPreparer.removeLeftovers(context)
            assertTrue(film.exists())
        } finally {
            VideoPreparer.inUse -= film
        }
        VideoPreparer.removeLeftovers(context)
        assertFalse(film.exists())
    }

    @Test
    fun alteResteVerschwindenFrischeAufnahmenBleiben() {
        val old = File(VideoPreparer.folder(context), "alt.mp4").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 2 * 3_600_000) }
        val fresh = File(VideoPreparer.folder(context), "neu.mp4").apply { writeText("x") }
        VideoPreparer.removeLeftovers(context)
        assertFalse(old.exists())
        assertTrue(fresh.delete())
    }
}
