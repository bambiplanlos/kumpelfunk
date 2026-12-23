package de.kumpelfunk.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.client.android.Intents
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.crypto.ContactCode
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface ScanResult {
    class Code(val text: String) : ScanResult
    data object Cancelled : ScanResult
    data object CameraDenied : ScanResult
}

/** Liefert eine Funktion, die den Scanner öffnet. In Tests austauschbar. */
typealias QrScanner = @Composable (onResult: (ScanResult) -> Unit) -> () -> Unit

val LocalQrScanner = staticCompositionLocalOf<QrScanner> { { onResult -> cameraScanner(onResult) } }

@Composable
private fun cameraScanner(onResult: (ScanResult) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val text = result.contents
        onResult(
            when {
                text != null -> ScanResult.Code(text)
                result.originalIntent?.hasExtra(Intents.Scan.MISSING_CAMERA_PERMISSION) == true -> ScanResult.CameraDenied
                else -> ScanResult.Cancelled
            },
        )
    }
    return {
        launcher.launch(
            ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("").setBeepEnabled(false)
                .setOrientationLocked(false),
        )
    }
}

/** Immer schwarz auf weiß, damit ihn jede Kamera auch im dunklen Design liest. */
fun qrBitmap(text: String): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 600, 600)
    val pixels = IntArray(matrix.width * matrix.height) {
        if (matrix[it % matrix.width, it / matrix.width]) Color.BLACK else Color.WHITE
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}

/** Der Code auf einem Bild, auch wenn er dort nur ein Teil ist wie auf einem Bildschirmfoto. null, wenn keiner zu erkennen ist. */
fun readQr(bitmap: Bitmap): String? {
    // Durchsichtiges zählte sonst als schwarz.
    val solid = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    Canvas(solid).apply { drawColor(Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
    val pixels = IntArray(solid.width * solid.height)
    solid.getPixels(pixels, 0, solid.width, 0, 0, solid.width, solid.height)
    val source = RGBLuminanceSource(solid.width, solid.height, pixels)
    val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
    for (binarizer in listOf(HybridBinarizer(source), GlobalHistogramBinarizer(source))) {
        try {
            return MultiFormatReader().decode(BinaryBitmap(binarizer), hints).text
        } catch (_: NotFoundException) {
        }
    }
    return null
}

private fun codeFolder(context: Context) = File(context.cacheDir, "code")

fun clearSharedCodes(context: Context) { codeFolder(context).deleteRecursively() }

/** Öffnet die Auswahl von Teilen. Die Datei enthält nur den Code. */
fun shareCode(context: Context, text: String, fileName: String = "Kumpelfunk-Code.png") {
    val folder = codeFolder(context).apply { mkdirs() }
    val file = File(folder, fileName)
    file.outputStream().use { qrBitmap(text).compress(Bitmap.CompressFormat.PNG, 100, it) }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    context.startActivity(Intent.createChooser(send, null))
}

/** Gehört nicht in den UI-Thread. */
fun ownCodeText(container: AppContainer): String? = container.store.let { store ->
    store.username()?.let { ContactCode.encode(it, store.identityKeyPair.publicKey.serialize(), store.displayName()!!) }
}

@Composable
fun OwnCode(container: AppContainer) {
    val bitmap by produceState<Bitmap?>(null) {
        value = withContext(Dispatchers.IO) {
            ownCodeText(container)?.let(::qrBitmap)
        }
    }
    bitmap?.let {
        Image(it.asImageBitmap(), stringResource(R.string.own_code), Modifier.size(240.dp), filterQuality = FilterQuality.None)
    }
}
