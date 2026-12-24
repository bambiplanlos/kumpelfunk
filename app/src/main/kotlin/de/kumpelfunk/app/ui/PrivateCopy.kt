package de.kumpelfunk.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/** Android zeigt sonst nach dem Kopieren eine Vorschau mit dem Text der Nachricht. Ältere Versionen übergehen die Angabe. */
fun privateClip(text: String): ClipData = ClipData.newPlainText(null, text).apply {
    description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
}

fun copyPrivately(context: Context, text: String) =
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(privateClip(text))
