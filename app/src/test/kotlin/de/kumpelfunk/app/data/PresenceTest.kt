package de.kumpelfunk.app.data

import de.kumpelfunk.app.security.AppLock
import de.kumpelfunk.app.security.isShut
import kotlin.test.Test
import kotlin.test.assertEquals

class PresenceTest {
    private var time = 0L
    private val lock = AppLock { time }
    private var lockEnabled = true
    private var account = true
    private var phoneLocked = false
    private val reports = mutableListOf<Boolean>()
    private val presence = Presence({ phoneLocked }, { !isShut(lock.locked.value, lockEnabled, deviceSecure = true) }, { account }, reports::add)

    /** Wie in MainActivity: erst die Sperre, dann „sichtbar“. */
    private fun come() {
        lock.onForeground()
        presence.setVisible(true)
    }

    private fun leave() {
        lock.onBackground()
        presence.setVisible(false)
    }

    private fun unlock() {
        lock.onUnlocked()
        presence.update()
    }

    @Test
    fun erstNachDemEntsperrenOnline() {
        come()
        assertEquals(emptyList(), reports)
        unlock()
        assertEquals(listOf(true), reports)
        leave()
        assertEquals(listOf(true, false), reports)
    }

    /** Nach mehr als einer Minute ist die App wieder gesperrt. Bis zum Entsperren darf nichts „online“ melden. */
    @Test
    fun nachLangerPauseNichtVorDemEntsperren() {
        come()
        unlock()
        leave()
        reports.clear()
        time += 61_000
        come()
        assertEquals(emptyList(), reports)
        unlock()
        assertEquals(listOf(true), reports)
    }

    /** Kurz weg, etwa für die Kamera: Solange ist man nicht online. */
    @Test
    fun kurzWegUndZurueck() {
        come()
        unlock()
        leave()
        time += 10_000
        presence.update()
        assertEquals(listOf(true, false), reports)
        come()
        assertEquals(listOf(true, false, true), reports)
    }

    /** Beim Drehen kommt nur noch einmal „sichtbar“. */
    @Test
    fun drehenMeldetNichts() {
        come()
        unlock()
        come()
        presence.update()
        assertEquals(listOf(true), reports)
    }

    /** Weckruf, Abholen und Anruf über dem Sperrbildschirm machen die App nicht sichtbar, auch wenn sie noch entsperrt ist. */
    @Test
    fun imHintergrundNieOnline() {
        lock.onUnlocked()
        presence.update()
        presence.setVisible(false)
        assertEquals(emptyList(), reports)
    }

    /** Leuchtet der Bildschirm nur auf, zählt es nicht, selbst wenn Android die App dahinter für sichtbar hält. */
    @Test
    fun hinterDemSperrbildschirmErstNachDemEntsperren() {
        lock.onUnlocked()
        phoneLocked = true
        come()
        presence.update()
        assertEquals(emptyList(), reports)
        phoneLocked = false
        presence.update()
        assertEquals(listOf(true), reports)
        // Und zurück, falls die App dabei sichtbar bleibt.
        phoneLocked = true
        presence.update()
        assertEquals(listOf(true, false), reports)
    }

    /** Bleibt der Rundruf vom Entsperren aus, holt der Anstoß aus MainActivity.onResume es nach. Er allein macht nichts sichtbar. */
    @Test
    fun zweiterAnstossHoltNurNachWasSchonSichtbarIst() {
        lock.onUnlocked()
        presence.update()
        assertEquals(emptyList(), reports)
        phoneLocked = true
        come()
        presence.update()
        assertEquals(emptyList(), reports)
        phoneLocked = false
        presence.update()
        assertEquals(listOf(true), reports)
        // Beim Drehen kommt beides noch einmal.
        come()
        presence.update()
        assertEquals(listOf(true), reports)
        leave()
        presence.update()
        assertEquals(listOf(true, false), reports)
    }

    /** Ohne Sperre auf dem Handy meldet Android nie „gesperrt“, dann genügt „sichtbar“. */
    @Test
    fun handyOhneSperreIstGleichOnline() {
        val presence = Presence({ false }, { !isShut(locked = true, enabled = true, deviceSecure = false) }, { true }, reports::add)
        presence.setVisible(true)
        assertEquals(listOf(true), reports)
    }

    @Test
    fun sperreEinschaltenOhneJeEntsperrt() {
        lockEnabled = false
        come()
        assertEquals(listOf(true), reports)
        lockEnabled = true
        presence.update()
        assertEquals(listOf(true, false), reports)
    }

    @Test
    fun ohneKontoNichtOnline() {
        account = false
        come()
        unlock()
        assertEquals(emptyList(), reports)
        account = true
        presence.update()
        account = false
        presence.update()
        assertEquals(listOf(true, false), reports)
    }
}
