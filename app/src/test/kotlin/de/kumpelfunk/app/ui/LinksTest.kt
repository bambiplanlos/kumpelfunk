package de.kumpelfunk.app.ui

import androidx.compose.ui.graphics.Color
import java.net.IDN
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinksTest {
    private fun found(text: String) = webLinks(text).map { text.substring(it.first, it.last + 1) }
    private fun target(link: String) = linkTarget(link) { runCatching { IDN.toASCII(it) }.getOrNull() }

    @Test
    fun findetNurWebadressen() {
        assertEquals(listOf("https://a.de/x?y=1#z", "http://b.org"), found("Guck https://a.de/x?y=1#z und http://b.org"))
        assertEquals(listOf("www.kino.de"), found("auf www.kino.de steht es"))
        assertEquals(listOf("HTTPS://A.DE"), found("HTTPS://A.DE"))
        for (text in listOf("anna@www.de", "javascript:alert(1)", "tel:0123", "intent://x.de", "file:///sdcard", "18.30 Uhr", "http://", "https://x", "xhttps://a.de", "www.")) {
            assertEquals(emptyList(), found(text), text)
        }
    }

    @Test
    fun satzzeichenAmEndeGehoerenNichtDazu() {
        assertEquals(listOf("https://a.de/b"), found("Schau (https://a.de/b)."))
        assertEquals(listOf("https://a.de/b_(c)"), found("https://a.de/b_(c), gut"))
        assertEquals(listOf("https://a.de"), found("„https://a.de“"))
        assertEquals(listOf("https://a.de/b"), found("https://a.de/b?!…"))
    }

    @Test
    fun unsichtbaresUndRueckstrichBeendenDenLink() {
        assertEquals(listOf("https://a.de/x"), found("https://a.de/x\u202Egnp.exe"))
        assertEquals(listOf("https://a.de/x"), found("https://a.de/x\u200By"))
        assertEquals(listOf("https://a.de"), found("https://a.de\\@boese.de"))
    }

    /** Was in der Nachfrage steht, muss auch das sein, was sich öffnet. */
    @Test
    fun nachfrageNenntDenEchtenRechner() {
        assertEquals("boese.example", target("https://bank.de@boese.example/login")!!.host)
        assertEquals("boese.example", target("https://bank.de:pw@boese.example:8443/@bank.de")!!.host)
        assertEquals(LinkTarget("https://www.kino.de/a", "www.kino.de"), target("www.kino.de/a"))
        assertEquals(LinkTarget("https://xn--mller-kva.de/ä", "xn--mller-kva.de"), target("https://müller.de/ä"))
        assertEquals("http://a.de:80?x=@b.de", target("HTTP://A.de:80?x=@b.de")!!.url)
        assertEquals("a.de", target("https://a.de?x=@b.de")!!.host)
        assertNull(target("https://a..de/"))
        assertNull(target("https://[::1]/"))
        assertNull(target("https://a.de:8x/"))
    }

    @Test
    fun linksSindAufJederBlaseLesbar() {
        val ink = Color.White
        for (ground in listOf(0xFFFFFFFF, 0xFF000000, 0xFF5A21C8, 0xFFB5531C, 0xFFE8E0D8, 0xFF1D2340).map(::Color)) {
            val color = linkColor(ground, ink, Color(0xFFB5531C))
            assertTrue(color == ink || contrast(color, ground) >= 4.5f, "$ground")
        }
    }

    /** Der Text kommt von anderen und kann die Anzeige aufhalten sollen. */
    @Test
    fun vieleKlammernHaltenNichtsAuf() {
        val text = "https://a.de/" + ")".repeat(60_000)
        // Der erste Lauf misst vor allem, wie lange der PC zum Warmwerden braucht.
        found(text)
        val start = System.nanoTime()
        assertEquals(listOf("https://a.de/"), found(text))
        val millis = (System.nanoTime() - start) / 1_000_000
        assertTrue(millis < 300, "$millis ms")
    }

    @Test
    fun einfacheAnfuehrungszeichenGehoerenNichtDazu() {
        assertEquals(listOf("https://a.de"), found("‚https://a.de‘"))
        assertEquals(listOf("https://a.de"), found("›https://a.de‹"))
    }

    @Test
    fun gueltigeNamenLassenSichOeffnen() {
        // Den prüfenden Umschreiber brauchen sie nicht, er lehnt manche davon ab.
        fun host(link: String) = linkTarget(link) { null }?.host
        assertEquals("r3---sn-4g5e.googlevideo.com", host("https://r3---sn-4g5e.googlevideo.com/x"))
        assertEquals("mein_blog.example.com", host("https://mein_blog.example.com"))
        assertNull(host("https://xn--ungeprueft.de"))
        assertEquals("192.168.0.1", host("http://192.168.0.1:80/"))
        for (odd in listOf("http://010.0.0.1", "http://1.2.3", "http://0x7f.1", "http://300.1.1.1")) assertNull(host(odd), odd)
    }

    /** Das Umschreiben fremder Schrift dauert mit der Länge immer länger und liefe beim Antippen. */
    @Test
    fun ueberlangeNamenWerdenGarNichtErstUmgeschrieben() {
        assertNull(linkTarget("https://" + "漢".repeat(300) + ".de") { error("nicht umschreiben") })
    }
}
