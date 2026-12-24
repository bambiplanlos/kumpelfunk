package de.kumpelfunk.core.client

import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.combinedState
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class GroupKeysTest {
    private val k1 = ByteArray(33) { 1 }
    private val k2 = ByteArray(33) { 2 }
    private val mine = ByteArray(33) { 9 }
    private val me = "bob" to mine

    private fun group(vararg keys: Pair<String, ByteArray>, members: List<String> = listOf("uwe", "bob", "anna")) =
        Group("g", "Gruppe", members, "uwe", 1, keys = keys.associate { it.first to fingerprint(it.second) })

    private fun anna(key: ByteArray?, pending: ByteArray? = null, verified: Boolean = false) =
        { name: String -> if (name == "anna") Contact("anna", identityKey = key, pendingIdentityKey = pending, verified = verified) else null }

    @Test
    fun standJeMitglied() {
        val stated = group("anna" to k1)
        fun standing(group: Group, key: ByteArray?, pending: ByteArray? = null, verified: Boolean = false) =
            keyStanding(group, anna(key, pending, verified)("anna"))
        assertEquals(KeyStanding.VERIFIED, standing(group("anna" to k2), k1, verified = true))
        assertEquals(KeyStanding.MATCHES, standing(stated, k1))
        assertEquals(KeyStanding.UNKNOWN, standing(group(), k1))
        assertEquals(KeyStanding.UNKNOWN, standing(stated, null))
        assertEquals(KeyStanding.UNKNOWN, keyStanding(stated, null))
        assertEquals(KeyStanding.MISMATCH, standing(stated, k2))
        assertEquals(KeyStanding.MISMATCH, standing(stated, k1, pending = k2))
        assertEquals(KeyStanding.MATCHES, standing(stated, k2, pending = k1))
        assertEquals(KeyStanding.MISMATCH, standing(stated, k1, pending = k2, verified = true))
    }

    @Test
    fun genanntesAendertNurDerQrCode() {
        val stated = group("anna" to k1)
        assertEquals(fingerprint(k1), vouch(stated, me, anna(k2))["anna"])
        assertEquals(fingerprint(k2), vouch(stated, me, anna(k2, verified = true))["anna"])
        assertEquals(fingerprint(k1), vouch(group(), me, anna(k1, pending = k2))["anna"])
        assertEquals(fingerprint(mine), vouch(group("bob" to k1), me, anna(k1))["bob"])
        assertNull(vouch(stated, me) { null }["uwe"])
        // Auch über Ehemalige bleibt die Angabe, sonst machte Entfernen und Hinzufügen einen falschen Schlüssel echt.
        assertEquals(setOf("anna", "bob"), vouch(group("anna" to k1, members = listOf("bob", "uwe")), me) { null }.keys)
    }

    @Test
    fun eigeneSichtLaesstUnbestaetigtesWeg() {
        assertEquals(mapOf("bob" to fingerprint(mine), "anna" to fingerprint(k1)), ownView(group(), me, anna(k1)))
        assertEquals(setOf("bob"), ownView(group(), me, anna(k1, pending = k2)).keys)
        assertEquals(ownView(group(), me, anna(k1)), ownView(group(), me, anna(k1, verified = true)))
    }

    @Test
    fun ungueltigeAngabenFallenEinzelnWeg() {
        val good = fingerprint(k1)
        val given = mapOf("anna" to good, "bob" to "x", "uwe" to good.dropLast(4), "eve" to good)
        assertEquals(mapOf("anna" to good), cleanKeys(given, listOf("anna", "bob", "uwe")))
    }

    @Test
    fun hinweiseHoechstensEinerJeMitgliedEigenerZuerst() {
        val group = group()
        val view = ownView(group, me, anna(k1))
        val wrong = mapOf("anna" to fingerprint(k2), "bob" to fingerprint(k2))
        val found = keyWarnings(group, "bob", mapOf("uwe" to wrong, "anna" to wrong), view)
        assertEquals(listOf("bob", "anna"), found.map { it.subject })
        // Was man selbst nicht kennt oder was übereinstimmt, bleibt still.
        assertEquals(emptyList(), keyWarnings(group, "bob", mapOf("uwe" to mapOf("uwe" to fingerprint(k2), "anna" to fingerprint(k1))), view))
        // Wer nicht dabei ist, zählt nicht.
        assertEquals(emptyList(), keyWarnings(group, "bob", mapOf("eve" to wrong), view))
        assertNotEquals(found[0].id, found[1].id)
        // Ein ausgeblendeter macht dem nächsten Platz.
        val next = keyWarnings(group, "bob", mapOf("uwe" to wrong, "anna" to wrong), view) { it == found[0] }
        assertEquals("bob", next[0].subject)
        assertNotEquals(found[0].reporter, next[0].reporter)
    }

    @Test
    fun standUnterDerNachricht() {
        assertEquals(MessageState.SENT, combinedState(listOf(MessageState.SENT, MessageState.BLOCKED_GROUP_KEY)))
        assertEquals(MessageState.BLOCKED_GROUP_KEY, combinedState(listOf(MessageState.BLOCKED_GROUP_KEY, MessageState.NOT_DELIVERED)))
        assertEquals(MessageState.BLOCKED_KEY_CHANGE, combinedState(listOf(MessageState.BLOCKED_KEY_CHANGE)))
    }
}
