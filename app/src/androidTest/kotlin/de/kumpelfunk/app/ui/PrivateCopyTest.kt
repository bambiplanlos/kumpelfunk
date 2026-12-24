package de.kumpelfunk.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateCopyTest {
    @Test
    fun kopierterTextGiltAlsVertraulich() {
        val clip = privateClip("Hallo")
        assertEquals("Hallo", clip.getItemAt(0).text)
        assertTrue(clip.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
    }
}
