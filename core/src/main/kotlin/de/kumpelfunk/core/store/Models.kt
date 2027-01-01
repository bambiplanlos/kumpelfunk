package de.kumpelfunk.core.store

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.Ciphertext

enum class MessageState {
    WAITING, SENT, DELIVERED, NOT_DELIVERED, BLOCKED_KEY_CHANGE, RECEIVED, UNDECRYPTABLE,
    /** Der Schlüssel des Mitglieds passt nicht zu dem, den der Verwalter nennt. */
    BLOCKED_GROUP_KEY,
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
    /** false, wenn man sich nur aus einer Gruppe kennt. Dann fehlt der Name in Kontakten und Chats. */
    val listed: Boolean = true,
    /** Der Kontakt hat das aktuelle eigene Profilbild oder bekommt es gerade. */
    val hasPicture: Boolean = false,
    /** Selbst vergebener Name. Bleibt auf diesem Handy. */
    val nickname: String? = null,
    /** Nur mit dem Geheimcode zu sehen. */
    val hidden: Boolean = false,
    /** Wie sich der Kontakt selbst nennt. Darf mehrfach vorkommen. */
    val name: String? = null,
    /** Hat sich gemeldet, ist aber noch nicht angenommen. */
    val request: Boolean = false,
    /** Der Kontakt kennt den aktuellen eigenen Namen oder bekommt ihn gerade. */
    val knowsName: Boolean = false,
    /** Was der Kontakt über seine Interessen sagt. */
    val interests: List<String> = emptyList(),
    /** Der Kontakt kann eigene Interessen haben. Wieder false, sobald das Leeren bestätigt angekommen ist. */
    val knowsInterests: Boolean = false,
    /** Seit wann er angenommen ist. 0 heißt schon vor Version 1.21, null noch gar nicht. */
    val addedAt: Long? = null,
)

/** Nur angenommene Kontakte, deren Schlüssel feststeht. Gilt für Anrufe, Status und Momente in beide Richtungen. */
val Contact.reachable: Boolean get() = listed && !request && !blocked && pendingIdentityKey == null

/** Der Name, den der Kontakt sich selbst gegeben hat. */
val Contact.ownTitle: String get() = name ?: username

/** Was die Oberfläche zeigt. */
val Contact.title: String get() = nickname ?: ownTitle

/** null, wenn nichts Sichtbares übrig bleibt. Richtungszeichen könnten einen anderen Namen vortäuschen. */
fun cleanNickname(text: String): String? = cleanLine(text, MAX_NICKNAME)

/** Eine Zeile ohne Steuer- und Richtungszeichen, höchstens [max] lang. */
fun cleanLine(text: String, max: Int): String? = text
    .filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() || it == '\u2028' || it == '\u2029' }
    // Auch ein Eingabefeld kann schon mitten in einem Emoji abgeschnitten haben.
    .trim().take(max).dropLastWhile(Char::isHighSurrogate).trimEnd().ifEmpty { null }

const val MAX_NICKNAME = 40
const val MAX_INTERESTS = 5
const val MAX_INTEREST = 20

/** Höchstens fünf kurze Wörter, jedes nur einmal. */
fun cleanInterests(words: List<String>): List<String> =
    words.asSequence().mapNotNull { cleanLine(it, MAX_INTEREST) }.distinctBy { it.lowercase() }.take(MAX_INTERESTS).toList()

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
    /** Wer sie geschrieben hat. Nur bei empfangenen Gruppennachrichten gesetzt. */
    val sender: String? = null,
    /** Kam im Einzelchat an, während eine Schlüssel-Warnung offen war. Bleibt auch nach dem Vergleichen. */
    val unsettled: Boolean = false,
) {
    /** Ihre Zeit ist um, auch wenn sie noch nicht gelöscht ist, etwa weil das Handy schlief. */
    fun isOver(now: Long) = expiresAt != null && expiresAt <= now

    /** Eine eigene Nachricht. Reaktionen, das Einstellen des Selbstlöschens und Hinweise sind kein Schreiben. */
    val isWritten: Boolean get() = outgoing && (content is Content.Text || content is Content.Attachment)

    /** Eine eigene Nachricht oder ein eigener Anruf. [Content.CONTACT_STARTS] sagt dasselbe für den Speicher. */
    val isContact: Boolean get() = isWritten || outgoing && content is Content.CallNotice
}

enum class GroupStatus { INVITED, ACTIVE, LEFT, REMOVED }

data class Group(
    val id: String,
    val name: String,
    /** Einschließlich einem selbst, solange man dabei ist. */
    val members: List<String>,
    val admin: String,
    val revision: Int,
    val timer: Int? = null,
    val status: GroupStatus = GroupStatus.ACTIVE,
    val muted: Boolean = false,
    /** Nur mit dem Geheimcode zu sehen. */
    val hidden: Boolean = false,
    /** Fingerabdrücke der Schlüssel, für die der Verwalter bürgt. */
    val keys: Map<String, String> = emptyMap(),
) {
    val chat: String get() = GROUP_PREFIX + id

    companion object {
        /** Kommt in Benutzernamen nicht vor. */
        private const val GROUP_PREFIX = "#"
        const val MAX_MEMBERS = 50
        const val MAX_NAME = 50

        /** Kennung der Gruppe oder null, wenn [chat] ein Einzelchat ist. */
        fun idOf(chat: String): String? = if (chat.startsWith(GROUP_PREFIX)) chat.substring(1) else null
    }
}

/** Was man mit einem Mitglied einer Gruppe über die Schlüssel ausgetauscht hat. */
data class GroupPeer(
    val group: String, val member: String,
    /** Fingerabdrücke, die dieses Mitglied zuletzt gemeldet hat. */
    val report: Map<String, String>? = null,
    /** Kennung und Zeit der Angabe, die es zuletzt von hier bekommen hat. */
    val told: String? = null, val toldAt: Long = 0,
    /** Weggetippte Hinweise zu diesem Mitglied, mit Leerzeichen getrennt. */
    val dismissed: String? = null,
)

/** Stand einer Gruppennachricht bei einem Mitglied. [envelopeId] kennt auch der Server, [messageId] nur die Gruppe. */
data class Delivery(
    val envelopeId: String, val chat: String, val messageId: String, val member: String, val state: MessageState,
)

/** Was der Absender einer Gruppennachricht unter ihr sieht. */
fun combinedState(states: Collection<MessageState>): MessageState = when {
    states.isEmpty() -> MessageState.DELIVERED
    MessageState.WAITING in states -> MessageState.WAITING
    states.all { it == MessageState.NOT_DELIVERED } -> MessageState.NOT_DELIVERED
    states.all { it == MessageState.DELIVERED } -> MessageState.DELIVERED
    states.any { it == MessageState.SENT || it == MessageState.DELIVERED } -> MessageState.SENT
    MessageState.BLOCKED_GROUP_KEY in states -> MessageState.BLOCKED_GROUP_KEY
    else -> MessageState.BLOCKED_KEY_CHANGE
}

/** Je Person höchstens eine Reaktion auf eine Nachricht. [others] nach Benutzername. */
data class Reactions(val own: String? = null, val others: Map<String, String> = emptyMap())

/** Die gültigen Reaktionen je Nachricht. [rows] in Schreibreihenfolge, die jeweils letzte zählt. */
fun currentReactions(rows: List<StoredMessage>): Map<String, Reactions> {
    val result = mutableMapOf<String, Reactions>()
    for (row in rows) {
        val reaction = row.content as? Content.Reaction ?: continue
        // Die Antwort auf ein Treffen oder eine Umfrage ist kein Smiley und nimmt auch keins zurück.
        if (!reaction.isSmiley) continue
        // Kam sie nicht an, gilt weiter die vorige.
        if (row.state == MessageState.NOT_DELIVERED) continue
        val known = result[reaction.target] ?: Reactions()
        result[reaction.target] = if (row.outgoing) known.copy(own = reaction.emoji) else {
            val name = row.sender ?: row.chat
            known.copy(others = reaction.emoji?.let { known.others + (name to it) } ?: (known.others - name))
        }
    }
    return result.filterValues { it != Reactions() }
}

class OutboxItem(val messageId: String, val chat: String, val ciphertext: Ciphertext?)
