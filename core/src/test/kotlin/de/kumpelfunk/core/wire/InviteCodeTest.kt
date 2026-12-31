package de.kumpelfunk.core.wire

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class InviteCodeTest {
    private val code = "KUMPEL-D5SN-JKB2-25XV"

    @Test
    fun tippfehlerImWortKumpelZaehltNicht() {
        for (typed in listOf("kumbel-d5sn-jkb2-25xv", "Kumpl D5SN JKB2 25XV", "KUMPPEL-D5SN-JKB2-25XV", "kunpeld5snjkb225xv")) {
            assertEquals(InviteCode.hash(code), InviteCode.hash(typed), typed)
        }
    }

    @Test
    fun ohneDasWortKumpelReichenDieZwoelfZeichen() = assertEquals(InviteCode.hash(code), InviteCode.hash("d5sn jkb2 25xv"))

    @Test
    fun fehlerInDenZwoelfZeichenZaehlen() {
        for (typed in listOf("KUMPEL-D5SN-JKB2-25XW", "KUMPEL-D5SN-JKB2-25X", "KUMPEL-D5SN-JKB2", "KUMPEL")) {
            assertNotEquals(InviteCode.hash(code), InviteCode.hash(typed), typed)
        }
    }
}
