package de.kumpelfunk.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RoutesTest {
    private fun back(route: String, from: String? = null, glows: Boolean = true, toHidden: Boolean = false) = backFrom(route, from, toHidden, glows)

    @Test
    fun startGibtEsNurInDenNeuenStilen() {
        assertEquals("start", mainPage("start", glows = true))
        assertEquals("chats", mainPage("start", glows = false))
        assertEquals("contacts", mainPage("contacts", glows = false))
        assertEquals("start", homePage(glows = true))
        assertEquals("chats", homePage(glows = false))
    }

    /** Dort schließt sich der versteckte Bereich. */
    @Test
    fun startIstEineHauptseite() = assertEquals(setOf("start", "chats", "calendar", "contacts", "settings"), MAIN_PAGES)

    @Test
    fun chatFuehrtDorthinZurueckWoManHerkam() {
        for (from in MAIN_PAGES) for (route in listOf("chat/bob", "add", "add/scan", "moment", "invite/start")) assertEquals(from, back(route, from))
        assertEquals("start", back("chat/bob"))
        assertEquals("start", back("chat/bob", from = "verify/bob"), "nur Hauptseiten zählen")
    }

    @Test
    fun hauptseitenFuehrenZuStart() {
        for (route in listOf("chats", "contacts", "settings")) assertEquals("start", back(route, from = "contacts"))
    }

    @Test
    fun verstecktesFuehrtNieZuStart() {
        assertEquals("hidden", back("chat/bob", "start", toHidden = true))
        assertEquals("chats", back("hidden", "start"))
    }

    @Test
    fun alteStileBleibenWieBisher() {
        for (from in listOf(null, "contacts", "start")) for (route in listOf("chat/bob", "add", "moment", "contacts", "settings", "hidden", "invite/start")) {
            assertEquals("chats", back(route, from, glows = false))
        }
    }

    @Test
    fun unterseitenInJedemStilGleich() {
        for (glows in listOf(true, false)) {
            fun check(route: String, wanted: String) = assertEquals(wanted, back(route, "contacts", glows))
            check("verify/bob", "chat/bob")
            check("contact/bob", "chat/bob")
            check("contact/#g", "chat/#g")
            check("members/g", "contact/#g")
            check("newgroup", "add")
            check("invite", "add")
            check("wallpaper/", "settings/APPEARANCE")
            check("wallpaper/bob", "contact/bob")
            check("licenses", "settings/HELP")
            check("poll/bob", "chat/bob")
            check("poll/#g", "chat/#g")
            check("backup", "settings")
            check("settings/HELP", "settings")
            check("owncode/chats", "chats")
            check("owncode/start", mainPage("start", glows))
        }
        assertTrue("start" in MAIN_PAGES)
    }

    @Test
    fun treffenFuehrenZurueckWoManHerkam() {
        for (glows in listOf(true, false)) {
            assertEquals("calendar", backFrom("meeting/", "calendar", false, glows))
            assertEquals("chat/bob", backFrom("meeting/bob", "calendar", false, glows))
            assertEquals("chat/#g", backFrom("meeting/#g/m1", null, false, glows))
            assertEquals("calendar", backFrom("chat/bob", "calendar", false, glows))
            assertEquals(homePage(glows), backFrom("calendar", "calendar", false, glows))
        }
        assertEquals("chats", backFrom("news", "chats", false, true))
        assertEquals("chats", mainPage("news", false))
        assertEquals("news", mainPage("news", true))
    }

    @Test
    fun clipsFuehrenZurueckWoManHerkam() {
        for (route in listOf("clips/bob/x", "clip/new", "myclips")) {
            assertEquals("start", back(route, "start"))
            assertEquals("chats", back(route, "chats"))
            assertEquals("chats", back(route, "chats", glows = false))
        }
        assertEquals("myclips", back("myclips/x", "start"))
        // Was gerade lief, soll nach dem Verlassen nirgends gemerkt sein.
        assertEquals(listOf(true, true, false, false), listOf("clips/", "myclips/x", "myclips", "clip/new").map(::isDraft))
    }

    @Test
    fun interessenWerdenAmKommaGetrennt() = assertEquals(listOf("Fußball", "Kino", "Angeln"), interestWords(" Fußball,Kino,\nAngeln, "))
}
