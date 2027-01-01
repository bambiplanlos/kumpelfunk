package de.kumpelfunk.app.ui

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OrbitTest {
    @Test
    fun niemandUeberdecktDenAnderenOderRagtHinaus() {
        for (field in listOf(240f, 284f, 340f)) for (count in 0..4) for (degrees in 0 until 360 step 3) {
            val orbit = orbitLayout(field, count, degrees.toFloat())
            assertEquals(count, orbit.places.size)
            val name = "$field $count $degrees"
            for ((index, place) in orbit.places.withIndex()) {
                val (x, y) = place
                val half = orbit.friend / 2
                assertTrue(x - half >= -.01f && y - half >= -.01f && x + half <= field + .01f && y + half <= field + .01f, "$name ragt hinaus")
                assertTrue(hypot(x - field / 2, y - field / 2) >= (orbit.center + orbit.friend) / 2 + 4, "$name überdeckt die Mitte")
                for (other in orbit.places.drop(index + 1)) assertTrue(hypot(x - other.first, y - other.second) >= orbit.friend + 4, "$name überdeckt sich")
            }
        }
    }

    /** Tippflächen unter 48 dp trifft man schlecht. */
    @Test
    fun aufEinemSchmalenHandyNochGrossGenug() = assertTrue(orbitLayout(284f, 4, 0f).friend >= 48f)

    @Test
    fun ohneAnimationenOderBeimStromsparenStehtAllesStill() {
        assertTrue(mayMove(animations = 1f, saving = false))
        assertTrue(!mayMove(animations = 0f, saving = false))
        assertTrue(!mayMove(animations = 1f, saving = true))
    }
}
