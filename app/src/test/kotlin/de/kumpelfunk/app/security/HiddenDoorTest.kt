package de.kumpelfunk.app.security

import org.junit.Test
import kotlin.test.assertEquals

class HiddenDoorTest {
    private var now = 1_000_000L
    private val door = HiddenDoor { now }

    private fun away(seconds: Long): Boolean {
        door.onLeave()
        now += seconds * 1_000
        door.onReturn()
        return door.open.value
    }

    @Test
    fun schliesstSofortBeimVerlassen() {
        assertEquals(false, door.open.value)
        door.open()
        door.onLeave()
        assertEquals(false, door.open.value)
    }

    @Test
    fun bildAuswaehlenLaesstEineMinuteOffen() {
        door.open()
        door.onPick()
        assertEquals(true, away(59))
        door.onPicked()
        assertEquals(false, away(1))
        door.open()
        door.onPick()
        assertEquals(false, away(60))
        // Die abgelaufene Auswahl hält die nächste Tür nicht offen.
        door.open()
        assertEquals(false, away(1))
    }

    @Test
    fun filmenLaesstFuenfMinutenOffen() {
        door.open()
        door.onPick(HiddenDoor.RECORD_MILLIS)
        assertEquals(true, away(299))
        assertEquals(false, away(300))
        door.open()
        door.onPick()
        assertEquals(false, away(60))
    }

    @Test
    fun auswahlOhneOffeneTuerOeffnetNichts() {
        door.onPick()
        assertEquals(false, away(1))
    }
}
