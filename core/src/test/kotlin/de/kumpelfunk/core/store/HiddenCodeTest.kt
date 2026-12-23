package de.kumpelfunk.core.store

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class HiddenCodeTest {
    private val store = InMemoryKumpelfunkStore()

    @Test
    fun nurDerRichtigeCodePasst() {
        assertFalse(store.hasHiddenCode())
        assertFalse(store.isHiddenCode("Apfel77"))
        store.saveHiddenCode(" Apfel77 ")
        for (right in listOf("apfel77", "APFEL77", "Apfel77 ")) assertTrue(store.isHiddenCode(right), right)
        for (wrong in listOf("", "apf", "apfel7", "apfel777", "apfel 77")) assertFalse(store.isHiddenCode(wrong), wrong)
        store.saveHiddenCode("1234")
        assertFalse(store.isHiddenCode("apfel77"))
        assertTrue(store.isHiddenCode("1234"))
        store.removeHiddenCode()
        assertFalse(store.isHiddenCode("1234"))
    }

    @Test
    fun derCodeStehtNirgendsUndJedesMalAnders() {
        store.saveHiddenCode("apfel77")
        val first = store.hiddenCode()!!
        assertFalse("apfel77" in first.decodeToString())
        store.saveHiddenCode("apfel77")
        assertFalse(first.contentEquals(store.hiddenCode()))
    }

    @Test
    fun laenge() {
        assertNull(HiddenCode.normalize("  abc "))
        assertEquals("abcd", HiddenCode.normalize(" ABCD "))
        assertNull(HiddenCode.normalize("a".repeat(41)))
        assertFailsWith<IllegalArgumentException> { store.saveHiddenCode("abc") }
    }
}
