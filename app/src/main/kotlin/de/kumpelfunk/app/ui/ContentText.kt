package de.kumpelfunk.app.ui

import android.content.Context
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.Sticker
import de.kumpelfunk.app.data.stickerOf
import de.kumpelfunk.core.content.Content

/** Eine Zeile für Vorschau, Zitat, Kopie und Mitteilung. Was ältere Versionen statt Treffen, Umfrage und Sticker lesen, steht hier nie. */
fun shortText(context: Context, content: Content.Text): String =
    content.meeting?.let { meetingText(context, it) } ?: content.poll?.let { context.getString(R.string.poll_text, it.question) }
        ?: stickerOf(content)?.let { stickerText(context, it) } ?: content.text

fun stickerText(context: Context, sticker: Sticker): String = context.getString(R.string.sticker_text, context.getString(sticker.title))

fun onceText(context: Context, content: Content.Once): String = context.getString(if (content.isFilm) R.string.once_video else R.string.once_photo)
