package de.kumpelfunk.app.images

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import de.kumpelfunk.core.client.KumpelfunkClient
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

class InvalidImageException(cause: Throwable? = null) : Exception("invalid image", cause)

class PreparedImage(val jpeg: ByteArray, val width: Int, val height: Int)

/** Verkleinert und kodiert neu. Dadurch fallen Standort, Gerät und alle anderen Metadaten weg. */
class ImagePreparer(private val resolver: ContentResolver) {
    fun prepare(uri: Uri): PreparedImage {
        try {
            // Dreimal öffnen statt einmal alles laden: Die Datei kann größer als der Arbeitsspeicher sein.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            read(uri) { BitmapFactory.decodeStream(it, null, bounds) }
            val options = sampleOptions(bounds, MAX_SIDE) ?: throw InvalidImageException()
            val decoded = read(uri) { BitmapFactory.decodeStream(it, null, options) } ?: throw InvalidImageException()
            val orientation = try {
                read(uri) { ExifInterface(it) }
            } catch (_: IOException) {
                null
            }
            val result = render(decoded, orientation)
            val output = ByteArrayOutputStream()
            result.compress(Bitmap.CompressFormat.JPEG, QUALITY, output)
            return PreparedImage(output.toByteArray(), result.width, result.height)
        } catch (e: IOException) {
            throw InvalidImageException(e)
        } catch (e: SecurityException) {
            throw InvalidImageException(e)
        } catch (e: OutOfMemoryError) {
            throw InvalidImageException(e)
        }
    }

    private fun <T> read(uri: Uri, block: (InputStream) -> T): T =
        (resolver.openInputStream(uri) ?: throw InvalidImageException()).use(block)

    private fun render(bitmap: Bitmap, exif: ExifInterface?): Bitmap {
        val rotation = exif?.rotationDegrees ?: 0
        val swap = rotation % 180 != 0
        val scale = minOf(1f, MAX_SIDE.toFloat() / max(bitmap.width, bitmap.height))
        val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val matrix = Matrix().apply {
            postScale(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
            postTranslate(-width / 2f, -height / 2f)
            if (exif?.isFlipped == true) postScale(-1f, 1f)
            postRotate(rotation.toFloat())
            postTranslate((if (swap) height else width) / 2f, (if (swap) width else height) / 2f)
        }
        val result = Bitmap.createBitmap(if (swap) height else width, if (swap) width else height, Bitmap.Config.ARGB_8888)
        Canvas(result).apply {
            drawColor(Color.WHITE) // JPEG kennt keine Transparenz.
            drawBitmap(bitmap, matrix, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        }
        return result
    }

    private companion object {
        const val MAX_SIDE = 2048
        const val QUALITY = 85
    }
}

/** Mittiges Quadrat, klein genug für einen Umschlag. */
fun profilePicture(jpeg: ByteArray): ByteArray {
    val source = decodeForDisplay(jpeg, 640) ?: throw InvalidImageException()
    val side = minOf(source.width, source.height)
    val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
    var size = minOf(side, 320)
    while (true) {
        val small = Bitmap.createScaledBitmap(square, size, size, true)
        for (quality in listOf(85, 70, 50)) {
            val output = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, quality, output)
            if (output.size() <= KumpelfunkClient.MAX_PICTURE) return output.toByteArray()
        }
        size = size * 3 / 4
    }
}

/** Kleines Bild, das im Umschlag mitgeht. */
fun preview(picture: Bitmap): ByteArray {
    var side = 480
    while (true) {
        val small = shrink(picture, side)
        for (quality in listOf(75, 60, 45)) {
            val output = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, quality, output)
            if (output.size() <= KumpelfunkClient.MAX_PREVIEW) return output.toByteArray()
        }
        side = side * 3 / 4
    }
}

internal fun shrink(bitmap: Bitmap, side: Int): Bitmap {
    val scale = side.toFloat() / max(bitmap.width, bitmap.height)
    if (scale >= 1f) return bitmap
    return Bitmap.createScaledBitmap(
        bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1), (bitmap.height * scale).roundToInt().coerceAtLeast(1), true,
    )
}

/**
 * Dekodiert höchstens doppelt so groß wie nötig. null, wenn die Daten kein JPEG sind. Anderes verschickt die App nie, und
 * die übrigen Bildformate alter Android-Versionen haben bekannte Lücken.
 */
fun decodeForDisplay(data: ByteArray, maxSide: Int): Bitmap? {
    if (data.size < 3 || data[0] != 0xFF.toByte() || data[1] != 0xD8.toByte() || data[2] != 0xFF.toByte()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    val options = sampleOptions(bounds, maxSide) ?: return null
    return BitmapFactory.decodeByteArray(data, 0, data.size, options)
}

private fun sampleOptions(bounds: BitmapFactory.Options, maxSide: Int): BitmapFactory.Options? {
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    return BitmapFactory.Options().apply { inSampleSize = sample }
}
