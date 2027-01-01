package de.kumpelfunk.core.moments

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.MomentKind
import kotlinx.serialization.Serializable

/** Eigene: SHARING, bis kein Empfänger mehr wartet. FAILED heißt, dass er niemanden erreicht hat, NO_ROOM, dass der Server keinen Platz dafür hat. */
enum class MomentState { SHARING, SHARED, FAILED, RECEIVED, NO_ROOM }

/** Ohne beides alle Kontakte. [group] ist die Kennung einer Gruppe. */
@Serializable
data class MomentAudience(val group: String? = null, val people: List<String>? = null)

data class StoredMoment(
    val owner: String,
    val id: String,
    val content: Content.Moment,
    /** Bei eigenen: geteilt. */
    val receivedAt: Long,
    val expiresAt: Long,
    val seen: Boolean,
    val state: MomentState,
    /** Nur bei eigenen. */
    val recipients: List<String> = emptyList(),
    val seenBy: Set<String> = emptySet(),
) {
    val isClip: Boolean get() = content.kind == MomentKind.CLIP

    /** Wann er ungefähr geteilt wurde, nach der Uhr dieses Handys. */
    val sharedAt: Long get() = expiresAt - Moments.lifetime(content.kind)

    /** Steht die Uhr vor der Ankunft, wurde sie zurückgestellt. Dann lebte er sonst länger als versprochen. */
    fun isOver(now: Long) = now >= expiresAt || now < receivedAt - CLOCK_TOLERANCE

    private companion object { const val CLOCK_TOLERANCE = 60L * 60 * 1000 }
}
