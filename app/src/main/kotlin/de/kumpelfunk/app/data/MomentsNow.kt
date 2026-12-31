package de.kumpelfunk.app.data

import de.kumpelfunk.core.moments.StoredMoment

/** Was die Oberfläche an Momenten zeigt, je Liste ältester zuerst. */
class MomentsNow(val own: List<StoredMoment>, val others: List<StoredMoment>) {
    val all: List<StoredMoment> get() = own + others

    /** Alles, was sich an einem Moment ändern kann. Der Inhalt selbst bleibt immer gleich. */
    val key: List<Any> = all.map { listOf(it.owner, it.id, it.seen, it.state, it.seenBy, it.recipients, it.expiresAt) }
}
