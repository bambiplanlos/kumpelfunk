package de.kumpelfunk.core.crypto

import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ContactCodeTest {
    private val key = ByteArray(33) { if (it == 0) 5 else (it * 7).toByte() }

    @Test
    fun hinUndZurueck() {
        val (name, decoded, shown) = ContactCode.decode(ContactCode.encode("anna", key, "Änna: 1 ❤"))!!
        assertEquals("Änna: 1 ❤", shown)
        assertEquals("anna", name)
        assertContentEquals(key, decoded)
    }

    @Test
    fun fremdeCodesErgebenNull() {
        val short = ContactCode.encode("anna", key.copyOf(32), "Anna")
        val codes = listOf("", "https://example.org", "kumpelfunk:2:anna:AAAA", "kumpelfunk:1:anna:%%%", "kumpelfunk:1:A B:AAAA", short)
        val oldName = ContactCode.encode("anna", key, "Anna").replace("kumpelfunk:", "privio:")
        for (code in codes + oldName) assertNull(ContactCode.decode(code), code)
    }

    @Test
    fun einladungHinUndZurueck() {
        val secret = ContactCode.newSecret()
        val text = ContactCode.encodeInvitation("anna", key, "Änna: 1", "KUMPEL-0AB1-CD2E-FG3H", secret)
        val code = ContactCode.decode(text)!!
        assertEquals(listOf("anna", "Änna: 1", "KUMPEL-0AB1-CD2E-FG3H", secret), listOf(code.username, code.name, code.invite, code.secret))
        assertContentEquals(key, code.identityKey)
        for (bad in listOf(text.dropLast(1), "$text:x", text.replace("0AB1", "0AB"), text.substringBeforeLast(":"))) {
            assertNull(ContactCode.decode(bad), bad)
        }
        val plain = ContactCode.decode(ContactCode.encode("anna", key, "Anna"))!!
        assertEquals(null to null, plain.invite to plain.secret)
    }

    @Test
    fun codeBisVersion110GiltWeiter() {
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        val old = ContactCode.decode("kumpelfunk:1:anna:$encoded")!!
        assertEquals("anna" to null, old.username to old.name)
        assertContentEquals(key, old.identityKey)
    }
}
