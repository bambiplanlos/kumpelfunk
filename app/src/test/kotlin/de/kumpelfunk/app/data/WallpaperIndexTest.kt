package de.kumpelfunk.app.data

import kotlin.test.Test
import kotlin.test.assertEquals

class WallpaperIndexTest {
    private val photo = "photo-01234567-89ab-cdef-0123-456789abcdef"

    @Test
    fun alleFelderBleibenErhalten() {
        val all = mapOf(
            Wallpapers.ALL to Wallpaper(ChatBackground.MINE, clear = 0),
            Wallpapers.APP to Wallpaper(ChatBackground.PHOTO, photo, dim = 65),
            "bob" to Wallpaper(ChatBackground.PHOTO, photo, dim = 20, clear = 90),
        )
        assertEquals(all, wallpapersFromText(wallpapersToText(all)))
        assertEquals("bob\tPHOTO\t$photo\t20\t90", wallpapersToText(all).lines().last())
        assertEquals(listOf(5, 4, 5), wallpapersToText(all).lines().map { it.split("\t").size }, "Ohne eigenen Wert lesen es auch ältere Versionen")
    }

    /** So schreiben es alle Versionen bis 1.17.1, auch in ihre Sicherungen. */
    @Test
    fun zeilenMitVierFeldernBekommenDenStandard() = assertEquals(
        mapOf(
            Wallpapers.ALL to Wallpaper(ChatBackground.MINE, clear = null),
            "bob" to Wallpaper(ChatBackground.PHOTO, photo, dim = 20, clear = null),
            "eve" to Wallpaper(ChatBackground.LAKE, clear = 40),
        ),
        wallpapersFromText("\tMINE\t\t0\nbob\tPHOTO\t$photo\t20\neve\tLAKE\t\t0\t40"),
    )

    @Test
    fun kaputteWerteKostenNieDenHintergrund() {
        fun clear(field: String) = wallpapersFromText("bob\tLAKE\t\t0\t$field").getValue("bob").clear
        assertEquals(listOf(null, null, null, 0, 50, 80, 90, 90), listOf("", "viel", "99999999999", "-3", "50", "80", "90", "95").map(::clear))
        assertEquals(Wallpaper(ChatBackground.LAKE, dim = 80, clear = 10), wallpapersFromText("bob\tLAKE\t\t900\t10\tspäter")["bob"])
    }

    @Test
    fun unlesbareZeilenStoerenDieAnderenNicht() = assertEquals(
        mapOf("uwe" to Wallpaper(ChatBackground.STARS, clear = 25)),
        wallpapersFromText("\nbob\tLAKE\t\nanna\tGIBTESNICHT\t\t0\t25\nuwe\tSTARS\t\t0\t25"),
    )
}
