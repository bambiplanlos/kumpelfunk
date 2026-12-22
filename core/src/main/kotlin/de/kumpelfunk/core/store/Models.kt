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

class OutboxItem(val messageId: String, val chat: String, val ciphertext: Ciphertext?)
