package de.kumpelfunk.core.wire

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UsernameTest {
    @Test
    fun wandeltInKleinbuchstaben() = assertEquals("anna_1", Username.normalize("Anna_1"))

    @Test
    fun entferntLeerzeichenAmRand() = assertEquals("anna", Username.normalize(" anna "))

    @Test
    fun erlaubtGrenzlaengen() {
        assertEquals("abc", Username.normalize("abc"))
        assertEquals("a".repeat(24), Username.normalize("a".repeat(24)))
    }

    @Test
    fun lehntUngueltigeNamenAb() {
        for (name in listOf("", "ab", "a".repeat(25), "änna", "a b", "anna\nx", "anna:1")) {
            assertNull(Username.normalize(name), "sollte ungültig sein: $name")
        }
    }

    @Test
    fun zufaelligeKennungenSindGueltigUndVerschieden() {
        val names = List(500) { Username.random() }
        assertEquals(500, names.toSet().size)
        for (name in names) assertEquals(name, Username.normalize(name))
    }
}
