package de.kumpelfunk.app.video

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContracts

/** Nimmt mit der Kamera-App des Handys auf und hört nach zwei Minuten auf, wenn diese App das beachtet. */
class RecordVideo : ActivityResultContracts.CaptureVideo() {
    override fun createIntent(context: Context, input: Uri): Intent = super.createIntent(context, input)
        .putExtra(MediaStore.EXTRA_DURATION_LIMIT, VideoPreparer.MAX_MILLIS / 1000)
        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
