package de.kumpelfunk.app.ui

import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.Net
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.MomentAction
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.moments.MomentState
import de.kumpelfunk.core.moments.StoredMoment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClipRulesTest {
    private val hour = 3_600_000L
    private val day = 24 * hour

    private fun clip(owner: String, expiresAt: Long, seen: Boolean) = StoredMoment(
        owner, "$owner-$expiresAt", Content.Moment("x", MomentAction.SHARE, MomentKind.CLIP), 0, expiresAt, seen, MomentState.RECEIVED,
    )

    @Test
    fun erstDieNeuenDarinDerNeuesteZuerst() {
        val clips = listOf(clip("anna", 10, true), clip("bob", 20, false), clip("carl", 40, true), clip("dora", 30, false))
        assertEquals(listOf("dora", "bob", "carl", "anna"), clipOrder(clips).map { it.owner })
    }

    @Test
    fun restzeitInTagenDannStundenDannBald() {
        assertEquals(R.plurals.clip_days_left to 7, clipLeft(7 * day, 1))
        assertEquals(R.plurals.clip_days_left to 2, clipLeft(day + 1, 0))
        assertEquals(R.plurals.clip_days_left to 1, clipLeft(day, 0))
        assertEquals(R.plurals.clip_hours_left to 23, clipLeft(day - 1, 0))
        assertEquals(R.plurals.clip_hours_left to 1, clipLeft(hour, 0))
        assertEquals(null, clipLeft(hour - 1, 0))
        assertEquals(null, clipLeft(0, hour))
        // Eine zurückgestellte Uhr verspricht nie mehr als sieben Tage.
        assertEquals(R.plurals.clip_days_left to 7, clipLeft(9 * day, 0))
    }

    @Test
    fun mobilLaedtNurWasManAntipptOderErlaubt() {
        assertTrue(clipMayLoad(Net.FREE, mobile = false, asked = false))
        assertFalse(clipMayLoad(Net.COSTS, mobile = false, asked = false))
        assertTrue(clipMayLoad(Net.COSTS, mobile = true, asked = false))
        assertTrue(clipMayLoad(Net.COSTS, mobile = false, asked = true))
        // Ohne Netz nützt die Erlaubnis nichts, da hilft nur ein Versuch von Hand.
        assertFalse(clipMayLoad(Net.NONE, mobile = true, asked = false))
        assertFalse(clipMayLoad(null, mobile = true, asked = false))
    }

    @Test
    fun fuelltDenBildschirmNurWennWenigFehlt() {
        assertEquals(1f, clipZoom(720, 1280, 360f, 640f))
        assertEquals(1.25f, clipZoom(720, 1280, 360f, 800f), .001f)
        assertEquals(1f, clipZoom(1280, 720, 360f, 800f), "quer bleibt er ganz")
        assertEquals(1f, clipZoom(720, 1280, 800f, 360f), "gedreht auch")
    }
}
