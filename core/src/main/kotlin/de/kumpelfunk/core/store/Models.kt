package de.kumpelfunk.core.store

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.Ciphertext

enum class MessageState {
    WAITING, SENT, DELIVERED, NOT_DELIVERED, BLOCKED_KEY_CHANGE, RECEIVED, UNDECRYPTABLE
}

data class Contact(
    val username: String,
    val accountId: String? = null,
    val identityKey: ByteArray? = null,
    val verified: Boolean = false,
    /** Neuer, noch nicht bestätigter Schlüssel. Solange gesetzt, wird nichts gesendet. */
    val pendingIdentityKey: ByteArray? = null,
    val blocked: Boolean = false,
    /** Selbstlöschende Nachrichten: Sekunden, null heißt aus. */
    val timer: Int? = null,
)

data class StoredMessage(
    val id: String,
    val chat: String,
    val outgoing: Boolean,
    /** null, wenn die Nachricht nicht entschlüsselt werden konnte. */
    val content: Content?,
    val state: MessageState,
    val timestamp: Long,
    val read: Boolean,
    /** Wann diese Nachricht gelöscht wird. null, solange die Zeit nicht läuft. */
    val expiresAt: Long? = null,
)

/** Je Seite höchstens eine Reaktion auf eine Nachricht. */
data class Reactions(val own: String? = null, val other: String? = null)

/** Die gültigen Reaktionen je Nachricht. [rows] in Schreibreihenfolge, die jeweils letzte zählt. */
fun currentReactions(rows: List<StoredMessage>): Map<String, Reactions> {
    val result = mutableMapOf<String, Reactions>()
    for (row in rows) {
        val reaction = row.content as? Content.Reaction ?: continue
        // Kam sie nicht an, gilt weiter die vorige.
        if (row.state == MessageState.NOT_DELIVERED) continue
        val known = result[reaction.target] ?: Reactions()
        result[reaction.target] = if (row.outgoing) known.copy(own = reaction.emoji) else known.copy(other = reaction.emoji)
    }
    return result.filterValues { it != Reactions() }
}

class OutboxItem(val messageId: String, val chat: String, val ciphertext: Ciphertext?)
