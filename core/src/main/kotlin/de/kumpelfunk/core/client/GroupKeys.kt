package de.kumpelfunk.core.client

import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import java.security.MessageDigest
import java.util.Base64

/** Wie sicher der Schlüssel eines Mitglieds ist. */
enum class KeyStanding {
    /** Selbst per QR-Code geprüft. Das geht allem vor. */
    VERIFIED,
    /** Der Verwalter nennt denselben. */
    MATCHES,
    /** Der Verwalter hat nichts genannt, oder man kennt noch keinen Schlüssel. */
    UNKNOWN,
    /** Der Verwalter nennt einen anderen. Vielleicht hat der Server einen falschen untergeschoben. */
    MISMATCH,
}

/** [reporter] sieht bei [subject] einen anderen Schlüssel als man selbst. Wer recht hat, zeigt nur der QR-Code. */
data class KeyWarning(val subject: String, val reporter: String, val reported: String, val own: String) {
    val id: String get() = sha256Base64("$subject $reporter $reported $own".toByteArray())
}

fun fingerprint(key: ByteArray): String = sha256Base64(key)

private fun sha256Base64(data: ByteArray) = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(data))

private val FINGERPRINT = Regex("[A-Za-z0-9+/]{43}=")

/** Nur gültige Angaben über Mitglieder. Eine falsche verdirbt die übrigen nicht. */
fun cleanKeys(keys: Map<String, String>, members: Collection<String>): Map<String, String> =
    keys.filter { (name, key) -> name in members && FINGERPRINT.matches(key) }

/** Neue Angaben gehen vor. Die über Ehemalige bleiben, damit der Schutz mit dem Entfernen nicht endet. */
fun mergeKeys(before: Map<String, String>, news: Map<String, String>, members: Collection<String>): Map<String, String> {
    val all = before - news.keys + news
    if (all.size <= MAX_KEYS) return all
    val (present, former) = all.entries.partition { it.key in members }
    return (former.takeLast((MAX_KEYS - present.size).coerceAtLeast(0)) + present).associate { it.key to it.value }
}

private const val MAX_KEYS = 500

/** Ein neuer, noch nicht bestätigter Schlüssel zählt schon, denn unter ihm kommen Nachrichten an. */
fun keyStanding(group: Group, contact: Contact?): KeyStanding {
    if (contact == null) return KeyStanding.UNKNOWN
    val key = contact.pendingIdentityKey ?: contact.identityKey ?: return KeyStanding.UNKNOWN
    if (contact.verified && contact.pendingIdentityKey == null) return KeyStanding.VERIFIED
    val stated = group.keys[contact.username] ?: return KeyStanding.UNKNOWN
    return if (stated == fingerprint(key)) KeyStanding.MATCHES else KeyStanding.MISMATCH
}

/**
 * Was der Verwalter nennt. Einmal Genanntes ändert nur ein geprüfter QR-Code, und weggelassen wird es nie: Sonst könnte
 * der Server mit einem vorgetäuschten neuen Handy den Schutz für alle abschalten. Das gilt auch für Ehemalige.
 */
fun vouch(group: Group, own: Pair<String, ByteArray>, contact: (String) -> Contact?): Map<String, String> = buildMap {
    putAll(group.keys)
    for (member in group.members) {
        val known = contact(member)
        val key = when {
            member == own.first -> fingerprint(own.second)
            known?.identityKey != null && known.verified && known.pendingIdentityKey == null -> fingerprint(known.identityKey)
            else -> group.keys[member] ?: known?.identityKey?.let(::fingerprint)
        }
        if (key != null) put(member, key)
    }
}

/** Welche Schlüssel dieses Handy bestätigt kennt. Verrät nicht, wer per QR-Code geprüft oder blockiert ist. */
fun ownView(group: Group, own: Pair<String, ByteArray>, contact: (String) -> Contact?): Map<String, String> = buildMap {
    for (member in group.members) {
        val key = if (member == own.first) own.second else contact(member)?.takeIf { it.pendingIdentityKey == null }?.identityKey
        if (key != null) put(member, fingerprint(key))
    }
}

/** Höchstens ein Hinweis je Mitglied, ohne [hidden]. Der zum eigenen Schlüssel steht vorn, denn den kennt man sicher. */
fun keyWarnings(
    group: Group, me: String, reports: Map<String, Map<String, String>>, view: Map<String, String>, hidden: (KeyWarning) -> Boolean = { false },
): List<KeyWarning> =
    group.members.sortedByDescending { it == me }.mapNotNull { subject ->
        val own = view[subject] ?: return@mapNotNull null
        group.members.firstNotNullOfOrNull { reporter ->
            reports[reporter]?.get(subject)?.takeIf { reporter != me && it != own }?.let { KeyWarning(subject, reporter, it, own) }?.takeUnless(hidden)
        }
    }
