package de.kumpelfunk.app.ui

import android.content.Context
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.Net
import de.kumpelfunk.core.moments.Moments
import de.kumpelfunk.core.moments.StoredMoment

/** Unterscheidet Clips verschiedener Leute auch dann, wenn jemand eine Kennung nachmacht. */
internal val StoredMoment.key: String get() = "$owner/$id"

/** Erst die neuen, darin der neueste zuerst, danach die schon angesehenen. */
internal fun clipOrder(clips: List<StoredMoment>): List<StoredMoment> =
    clips.sortedWith(compareBy<StoredMoment> { it.seen }.thenByDescending { it.expiresAt }.thenBy { it.key })

private const val HOUR = 3_600_000L
private const val DAY = 24 * HOUR

/** Mehrzahltext und Zahl dazu, angebrochene Tage zählen mit. null heißt: weniger als eine Stunde. */
internal fun clipLeft(expiresAt: Long, now: Long): Pair<Int, Int>? {
    val left = (expiresAt - now).coerceAtMost(Moments.CLIP_LIFETIME)
    return when {
        left >= DAY -> R.plurals.clip_days_left to ((left + DAY - 1) / DAY).toInt()
        left >= HOUR -> R.plurals.clip_hours_left to (left / HOUR).toInt()
        else -> null
    }
}

/** Ob ein Clip laden darf, ohne dass es ungefragt Datenvolumen kostet. */
internal fun clipMayLoad(net: Net?, mobile: Boolean, asked: Boolean): Boolean = asked || net == Net.FREE || mobile && net == Net.COSTS

@Composable
internal fun clipLeftText(clip: StoredMoment): String =
    clipLeft(clip.expiresAt, System.currentTimeMillis())?.let { (text, count) -> pluralStringResource(text, count, count) } ?: stringResource(R.string.clip_ends_soon)

/** „Heute, 11:20 · noch 6 Tage“ */
@Composable
internal fun clipWhen(clip: StoredMoment): String {
    val context = LocalContext.current
    val now = System.currentTimeMillis()
    val day = dayText(context, clip.sharedAt, now)
    return stringResource(R.string.clip_when, if (daysAgo(clip.sharedAt, now) == 0L) "$day, ${clockText(context, clip.sharedAt)}" else day, clipLeftText(clip))
}

internal fun clipSize(context: Context, clip: StoredMoment): String = Formatter.formatShortFileSize(context, clip.content.size.toLong())

/**
 * Wie viel größer ein Clip gezeichnet wird, damit er den Bildschirm füllt. Hochkant fehlt dann an den Seiten ein schmaler Streifen.
 * Passt das Format gar nicht, bleibt er ganz zu sehen.
 */
internal fun clipZoom(width: Int, height: Int, screenWidth: Float, screenHeight: Float): Float {
    val across = screenWidth / width.coerceAtLeast(1)
    val down = screenHeight / height.coerceAtLeast(1)
    val zoom = maxOf(across, down) / minOf(across, down)
    return if (zoom <= 1.3f) zoom else 1f
}
