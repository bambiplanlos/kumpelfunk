package de.kumpelfunk.app.ui

import android.graphics.Bitmap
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
import com.google.zxing.BarcodeFormat
import com.google.zxing.client.android.Intents
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.crypto.ContactCode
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

@Composable
fun OwnCode(container: AppContainer) {
    val bitmap by produceState<Bitmap?>(null) {
        value = withContext(Dispatchers.IO) {
            val store = container.store
            store.username()?.let { qrBitmap(ContactCode.encode(it, store.identityKeyPair.publicKey.serialize())) }
        }
    }
    bitmap?.let {
        Image(it.asImageBitmap(), stringResource(R.string.own_code), Modifier.size(240.dp), filterQuality = FilterQuality.None)
    }
}
