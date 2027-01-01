package de.kumpelfunk.app.ui

import android.content.Context
import de.kumpelfunk.app.R
import de.kumpelfunk.core.content.Content

/** Eine Zeile für Vorschau, Zitat, Kopie und Mitteilung. Was ältere Versionen statt Treffen und Umfrage lesen, steht hier nie. */
fun shortText(context: Context, content: Content.Text): String =
    content.meeting?.let { meetingText(context, it) } ?: content.poll?.let { context.getString(R.string.poll_text, it.question) } ?: content.text

fun onceText(context: Context, content: Content.Once): String = context.getString(if (content.isFilm) R.string.once_video else R.string.once_photo)
