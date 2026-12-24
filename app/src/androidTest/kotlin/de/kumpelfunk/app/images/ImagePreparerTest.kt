package de.kumpelfunk.app.images

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class ImagePreparerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.cacheDir, "bild.jpg")
    private val preparer = ImagePreparer(context.contentResolver)

    @After
    fun after() { file.delete() }

    /** Linke Hälfte rot, rechte blau. */
    private fun writeImage(width: Int, height: Int, exif: ExifInterface.() -> Unit = {}): Uri {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLUE)
        canvas.drawRect(0f, 0f, width / 2f, height.toFloat(), Paint().apply { color = Color.RED })
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        ExifInterface(file).apply { exif(); saveAttributes() }
        return Uri.fromFile(file)
    }

    private fun decode(image: PreparedImage) = BitmapFactory.decodeByteArray(image.jpeg, 0, image.jpeg.size)

    @Test
    fun standortUndGeraetWerdenEntfernt() {
        val uri = writeImage(200, 100) {
            setLatLong(53.55, 9.99)
            setAttribute(ExifInterface.TAG_MODEL, "GEHEIMES-HANDY")
        }
        assertNotNull(ExifInterface(file).latLong)
        val result = preparer.prepare(uri)
        val exif = ExifInterface(result.jpeg.inputStream())
        assertNull(exif.latLong)
        assertNull(exif.getAttribute(ExifInterface.TAG_MODEL))
        assertTrue("GEHEIMES-HANDY" !in String(result.jpeg, Charsets.ISO_8859_1))
    }

    @Test
    fun gedrehtesBildStehtRichtig() {
        val uri = writeImage(200, 100) {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
        }
        val result = preparer.prepare(uri)
        assertEquals(100 to 200, result.width to result.height)
        val bitmap = decode(result)
        assertTrue(Color.red(bitmap.getPixel(50, 20)) > 200, "oben rot")
        assertTrue(Color.blue(bitmap.getPixel(50, 180)) > 200, "unten blau")
    }

    @Test
    fun grossesBildWirdVerkleinertKleinesNicht() {
        val large = preparer.prepare(writeImage(8000, 6000))
        assertEquals(2048 to 1536, large.width to large.height)
        assertEquals(2048, decode(large).width)
        val small = preparer.prepare(writeImage(300, 200))
        assertEquals(300 to 200, small.width to small.height)
    }

    @Test
    fun riesigeDateiBringtDieAppNichtZumAbsturz() {
        val uri = writeImage(300, 200)
        java.io.RandomAccessFile(file, "rw").use { it.setLength(700L * 1024 * 1024) }
        assertEquals(300, preparer.prepare(uri).width)
    }

    @Test
    fun profilbildIstQuadratischUndKleinGenug() {
        val noise = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888)
        val random = java.util.Random(1)
        noise.setPixels(IntArray(900 * 600) { random.nextInt() or (255 shl 24) }, 0, 900, 0, 0, 900, 600)
        val jpeg = java.io.ByteArrayOutputStream().also { noise.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
        val result = profilePicture(jpeg)
        assertTrue(result.size <= 40 * 1024)
        val bitmap = BitmapFactory.decodeByteArray(result, 0, result.size)
        assertEquals(bitmap.width, bitmap.height)

        // Aus der Mitte: links rot, rechts blau, gleich viel von beidem.
        val half = profilePicture(preparer.prepare(writeImage(1000, 400)).jpeg)
        val middle = BitmapFactory.decodeByteArray(half, 0, half.size)
        assertEquals(320 to 320, middle.width to middle.height)
        assertTrue(Color.red(middle.getPixel(140, 160)) > 200 && Color.blue(middle.getPixel(180, 160)) > 200)
        val tiny = profilePicture(preparer.prepare(writeImage(50, 20)).jpeg)
        assertEquals(20, BitmapFactory.decodeByteArray(tiny, 0, tiny.size).width)
        assertFailsWith<InvalidImageException> { profilePicture(byteArrayOf(1, 2)) }
    }

    @Test
    fun keinBildErgibtFehler() {
        file.writeText("das ist kein Bild")
        assertFailsWith<InvalidImageException> { preparer.prepare(Uri.fromFile(file)) }
        assertFailsWith<InvalidImageException> { preparer.prepare(Uri.fromFile(File(context.cacheDir, "fehlt.jpg"))) }
    }

    @Test
    fun anzeigeVerkleinertUndVertraegtUnsinn() {
        writeImage(2000, 1000)
        val bitmap = decodeForDisplay(file.readBytes(), 500)!!
        assertTrue(bitmap.width in 500..1000)
        assertNull(decodeForDisplay(byteArrayOf(1, 2, 3), 500))
        assertNull(decodeForDisplay(ByteArray(0), 500))
        val png = java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertNull(decodeForDisplay(png, 500), "Nur JPEG, alles andere verschickt die App nie")
    }
}
