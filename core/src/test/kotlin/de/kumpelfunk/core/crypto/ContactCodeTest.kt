package de.kumpelfunk.core.crypto

import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ContactCodeTest {
    private val key = ByteArray(33) { if (it == 0) 5 else (it * 7).toByte() }

    @Test
    fun hinUndZurueck() {
        val (name, decoded) = ContactCode.decode(ContactCode.encode("anna", key))!!
        assertEquals("anna", name)
        assertContentEquals(key, decoded)
    }

    @Test
    fun fremdeCodesErgebenNull() {
        val short = ContactCode.encode("anna", key.copyOf(32))
        val codes = listOf("", "https://example.org", "kumpelfunk:2:anna:AAAA", "kumpelfunk:1:anna:%%%", "kumpelfunk:1:A B:AAAA", short)
        val oldName = ContactCode.encode("anna", key).replace("kumpelfunk:", "privio:")
        for (code in codes + oldName) assertNull(ContactCode.decode(code), code)
    }
}
