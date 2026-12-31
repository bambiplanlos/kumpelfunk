package de.kumpelfunk.app.ui

import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.MomentsNow
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.moments.MomentAudience
import de.kumpelfunk.core.moments.MomentState
import de.kumpelfunk.core.moments.StoredMoment
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class MomentRulesTest {
    private fun moment(owner: String, id: String, expires: Long, seen: Boolean = false) =
        StoredMoment(owner, id, Content.Moment(id), 0, expires, seen, MomentState.RECEIVED)

    private val all = listOf(
        moment("anna", "a1", 10, seen = true), moment("bob", "b1", 20, seen = true), moment("bob", "b2", 30),
        moment("cem", "c1", 40), moment("dora", "d1", 50, seen = true),
    )

    @Test
    fun neuesStehtVornDannDasJuengste() = assertEquals(
        listOf(MomentCircle("cem", true), MomentCircle("bob", true), MomentCircle("dora", false), MomentCircle("anna", false)), momentCircles(all),
    )

    @Test
    fun rundgangZeigtNurNeuesUndBeiAngesehenenNurDiesenKontakt() {
        val circles = momentCircles(all)
        assertEquals(listOf("cem", "bob"), momentTour(circles, "cem"))
        assertEquals(listOf("bob"), momentTour(circles, "bob"))
        assertEquals(listOf("dora"), momentTour(circles, "dora"))
    }

    @Test
    fun beginntBeimErstenNeuenSonstVonVorn() {
        assertEquals("b2", all.start("bob")?.id)
        assertEquals("a1", all.start("anna")?.id)
        assertNull(all.start("uwe"))
    }

    @Test
    fun blaettertDurchAlleUndHoertDannAuf() {
        val tour = listOf("cem", "bob")
        assertEquals("b2", all.after(tour, "cem", "c1")?.id)
        assertNull(all.after(tour, "bob", "b2"))
        assertEquals("b1", all.before(tour, "bob", "b2")?.id)
        assertEquals("c1", all.before(tour, "bob", "b1")?.id)
        assertNull(all.before(tour, "cem", "c1"))
    }

    /** Beim Ansehen gelöscht, abgelaufen, blockiert oder ausgeblendet. */
    @Test
    fun verschwundenesGehtWeiterStattVonVorn() {
        val tour = listOf("cem", "bob")
        assertEquals("b2", all.filter { it.owner != "cem" }.after(tour, "cem", "c1")?.id)
        assertNull(all.filter { it.id != "b2" }.after(tour, "bob", "b2"))
        assertNull(emptyList<StoredMoment>().after(tour, "cem", "c1"))
        assertNull(all.filter { it.owner != "cem" }.before(tour, "cem", "c1"))
    }

    @Test
    fun alterWirdNieNegativ() {
        val minute = 60_000L
        assertEquals(R.string.moment_age_now to 0, momentAge(5 * minute, 0))
        assertEquals(R.string.moment_age_now to 0, momentAge(0, minute - 1))
        assertEquals(R.string.moment_age_minutes to 59, momentAge(0, 60 * minute - 1))
        assertEquals(R.string.moment_age_hours to 23, momentAge(0, 24 * 60 * minute - 1))
    }

    /** Verschwindet die gewählte Gruppe, bekommt ihn niemand, nie stattdessen alle. */
    @Test
    fun zaehltNurWerIhnWirklichBekommt() {
        val group = Group("g", "Kegeln", listOf("me", "bob", "fremd"), "me", 1, null, GroupStatus.ACTIVE)
        val choice = MomentChoice(listOf(Contact("anna"), Contact("bob")), listOf(group))
        assertEquals(2, choice.count(MomentAudience()))
        assertEquals(1, choice.count(MomentAudience(group = "g")))
        assertEquals(0, choice.count(MomentAudience(group = "")))
        assertEquals(0, choice.count(MomentAudience(group = "weg")))
        assertEquals(0, choice.count(MomentAudience(people = emptyList())))
        assertEquals(1, choice.count(MomentAudience(people = listOf("anna", "fremd"))))
    }

    @Test
    fun kuerzenZerschneidetKeinEmoji() {
        assertEquals("ab", shorten("ab😀", 3))
        assertEquals("ab😀", shorten("ab😀", 4))
        assertEquals("abc", shorten("abcd", 3))
    }

    @Test
    fun aenderungenWerdenBemerkt() {
        val before = moment("bob", "b", 10)
        fun key(moment: StoredMoment) = MomentsNow(emptyList(), listOf(moment)).key
        assertEquals(key(before), key(moment("bob", "b", 10)))
        for (after in listOf(before.copy(seen = true), before.copy(state = MomentState.SHARED), before.copy(seenBy = setOf("anna")))) {
            assertNotEquals(key(before), key(after))
        }
    }
}
