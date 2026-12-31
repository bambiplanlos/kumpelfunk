package de.kumpelfunk.app.ui

import de.kumpelfunk.app.R
import de.kumpelfunk.core.moments.StoredMoment

/** Ein Kontakt in der Reihe. [fresh]: Mindestens einen Moment kennt man noch nicht. */
internal data class MomentCircle(val owner: String, val fresh: Boolean)

/** Erst wer etwas Neues hat, dann die schon angesehenen, jeweils der jüngste Moment zuerst. */
internal fun momentCircles(others: List<StoredMoment>): List<MomentCircle> = others.groupBy { it.owner }
    .map { (owner, moments) -> MomentCircle(owner, moments.any { !it.seen }) to moments.maxOf { it.expiresAt } }
    .sortedWith(compareBy<Pair<MomentCircle, Long>> { !it.first.fresh }.thenByDescending { it.second }.thenBy { it.first.owner })
    .map { it.first }

/** Wen man nach dem Antippen von [owner] der Reihe nach sieht: bei Neuem auch das Neue danach, sonst nur diesen Kontakt. */
internal fun momentTour(circles: List<MomentCircle>, owner: String): List<String> =
    circles.filter { it.fresh }.map { it.owner }.dropWhile { it != owner }.ifEmpty { listOf(owner) }

internal fun List<StoredMoment>.at(owner: String, id: String?): StoredMoment? = firstOrNull { it.owner == owner && it.id == id }

/** Womit es bei [owner] losgeht: mit dem ersten neuen, sonst von vorn. */
internal fun List<StoredMoment>.start(owner: String): StoredMoment? = filter { it.owner == owner }.let { own -> own.firstOrNull { !it.seen } ?: own.firstOrNull() }

/** Der Moment nach [id]. null heißt fertig. Ist er selbst schon weg, geht es mit dem nächsten neuen weiter, nie von vorn. */
internal fun List<StoredMoment>.after(tour: List<String>, owner: String, id: String?): StoredMoment? {
    val own = filter { it.owner == owner }
    val index = own.indexOfFirst { it.id == id }
    val next = if (index >= 0) own.getOrNull(index + 1) else own.firstOrNull { !it.seen }
    return next ?: tour.dropWhile { it != owner }.drop(1).firstNotNullOfOrNull(::start)
}

/** Der Moment vor [id]. null heißt, es gibt keinen. */
internal fun List<StoredMoment>.before(tour: List<String>, owner: String, id: String?): StoredMoment? {
    val own = filter { it.owner == owner }
    val index = own.indexOfFirst { it.id == id }
    return own.getOrNull(index - 1) ?: tour.takeWhile { it != owner }.asReversed().firstNotNullOfOrNull { name -> lastOrNull { it.owner == name } }
}

/** Text und Zahl dazu. Eine verstellte Uhr ergibt nie etwas Negatives. */
internal fun momentAge(sharedAt: Long, now: Long): Pair<Int, Int> {
    val minutes = ((now - sharedAt) / 60_000).coerceAtLeast(0).toInt()
    return when {
        minutes < 1 -> R.string.moment_age_now to 0
        minutes < 60 -> R.string.moment_age_minutes to minutes
        else -> R.string.moment_age_hours to minutes / 60
    }
}
