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
    fun codeBisVersion110GiltWeiter() {
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        val old = ContactCode.decode("kumpelfunk:1:anna:$encoded")!!
        assertEquals("anna" to null, old.username to old.name)
        assertContentEquals(key, old.identityKey)
    }
}
