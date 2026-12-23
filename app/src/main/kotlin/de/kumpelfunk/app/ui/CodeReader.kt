package de.kumpelfunk.app.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import de.kumpelfunk.app.R
import de.kumpelfunk.app.images.ImagePreparer
import de.kumpelfunk.app.images.InvalidImageException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Liest einen QR-Code mit der Kamera oder von einem Bild. */
class CodeReader(val scan: () -> Unit, val pick: () -> Unit)

/** [onError] bekommt eine Meldung oder null, wenn die alte nicht mehr gilt. */
@Composable
fun codeReader(onError: (Int?) -> Unit, onText: (String) -> Unit): CodeReader {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scan = LocalQrScanner.current { result ->
        onError(null)
        when (result) {
            ScanResult.Cancelled -> Unit
            ScanResult.CameraDenied -> onError(R.string.scan_no_camera)
            is ScanResult.Code -> onText(result.text)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        onError(null)
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    val jpeg = ImagePreparer(context.contentResolver).prepare(uri).jpeg
                    readQr(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
                } catch (_: InvalidImageException) {
                    null
                }
            }
            if (text == null) onError(R.string.scan_no_code) else onText(text)
        }
    }
    return CodeReader(scan) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}
