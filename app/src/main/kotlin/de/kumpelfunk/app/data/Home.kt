package de.kumpelfunk.app.data

import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact

/** [concealed]: Die letzte Nachricht der Gruppe betrifft jemanden, der hier nicht erscheinen darf. Dann ohne Name und Text. */
class RecentChat(val chat: ChatPreview, val concealed: Boolean)

/** Alles, was die Startseite über andere zeigt. [fresh] sind die Kumpels der letzten 30 Tage. Wird bei jeder Änderung neu gerechnet und nirgends gespeichert. */
class HomeNow(val friends: Int, val fresh: Int, val orbit: List<Contact>, val recent: List<RecentChat>)

private const val ON_ORBIT = 4
private const val RECENT = 2
private const val FRESH = 30L * 24 * 60 * 60 * 1000

/**
 * Versteckte, Blockierte und offene Anfragen kommen nirgends vor. [chats] sind die sichtbaren, neueste zuerst.
 * [lastContact] sagt je Chat, wie neu der letzte echte Austausch ist, größer ist neuer.
 */
fun homeNow(contacts: List<Contact>, chats: List<ChatPreview>, lastContact: Map<String, Long>, now: Long = 0): HomeNow {
    val shy = contacts.filter { it.hidden || it.blocked }.map { it.username }.toSet()
    val friends = contacts.filter { it.listed && !it.request && it.username !in shy }
    val names = friends.map { it.username }.toSet()
    return HomeNow(
        friends.size,
        friends.count { (it.addedAt ?: 0).let { added -> added > 0 && added > now - FRESH } },
        // Bei Gleichstand bleibt die Reihenfolge, sonst tauschten sie bei jeder Änderung die Plätze.
        friends.sortedByDescending { lastContact[it.username] ?: Long.MIN_VALUE }.take(ON_ORBIT),
        chats.filter { it.last != null && (it.isGroup || it.username in names) }.take(RECENT).map { RecentChat(it, it.isGroup && it.last?.concerns { name -> name in shy } == true) },
    )
}

/** Ob eine Nachricht in einer Gruppe jemanden von [people] verrät, als Absender oder in einem Hinweis. */
internal fun StoredMessage.concerns(people: (String) -> Boolean): Boolean {
    val notice = content as? Content.GroupNotice
    // Beim Umbenennen steht dort der Name der Gruppe.
    return sender?.let(people) == true || notice != null && notice.change != Content.GroupChange.RENAMED && notice.names.any(people)
}
