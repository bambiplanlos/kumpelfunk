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
    fun vorschlaegeSindGueltigUndVerschieden() {
        for (name in listOf("thomas", "abc", "a".repeat(24), "thomas_47", "_12", "___", "123", "anna_", "a".repeat(18) + "_bcdef")) repeat(50) {
            val names = Username.suggestions(name)
            assertEquals(3, names.toSet().size)
            for (suggestion in names) assertEquals(suggestion, Username.normalize(suggestion), "aus $name")
        }
    }

    @Test
    fun vorschlagHaengtKeineZweiteZahlAn() {
        for (name in listOf("thomas", "thomas_47")) {
            for (suggestion in Username.suggestions(name)) assert(Regex("thomas_[0-9]{2,4}").matches(suggestion)) { suggestion }
        }
    }
}
