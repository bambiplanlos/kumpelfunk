package de.kumpelfunk.core.call

import de.kumpelfunk.core.call.VideoView.Support
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CallVideoTest {
    private var time = 1_000L
    private val video = CallVideo { time }

    /** Ein Gespräch läuft, der Bildschirm ist zu sehen, das Gegenüber kann Video. */
    private fun talking() {
        video.begin(camera = false)
        video.screen(visible = true, unlocked = true)
        video.connected()
        video.told(VideoNote().encode())
    }

    @Test
    fun kameraNurSichtbarUndEntsperrt() {
        video.begin(camera = false)
        video.camera(true)
        assertFalse(video.view.camera, "unsichtbar")
        video.screen(visible = true, unlocked = false)
        video.camera(true)
        assertFalse(video.view.camera, "gesperrt")
        video.screen(visible = true, unlocked = true)
        assertFalse(video.view.camera, "geht nicht nachträglich an")
        video.camera(true)
        assertTrue(video.view.camera)
        video.screen(visible = true, unlocked = false)
        assertFalse(video.view.camera, "im Gespräch gesperrt")
    }

    @Test
    fun videoGewaehltGehtAnSobaldDerBildschirmDaIst() {
        video.begin(camera = true)
        assertFalse(video.view.camera)
        video.screen(visible = false, unlocked = false)
        video.screen(visible = true, unlocked = true)
        assertTrue(video.view.camera)
        assertFalse(video.sending, "Vor dem Annehmen geht kein Bild hinaus")
        video.connected()
        assertTrue(video.sending)
    }

    @Test
    fun gesperrtGestartetBleibtDieKameraAus() {
        video.begin(camera = true)
        video.screen(visible = true, unlocked = false)
        video.screen(visible = true, unlocked = true)
        assertFalse(video.view.camera)
    }

    @Test
    fun nachDemVerlassenBleibtSieAus() {
        talking()
        video.camera(true)
        video.screen(visible = false, unlocked = true)
        assertFalse(video.view.camera || video.note().camera || video.sending)
        video.screen(visible = true, unlocked = true)
        assertFalse(video.view.camera)
        video.camera(true)
        assertTrue(video.view.camera)
    }

    @Test
    fun annehmenSchaltetKeineKameraEin() {
        video.screen(visible = true, unlocked = true)
        video.begin(camera = false)
        video.connected()
        video.told(VideoNote(camera = true).encode())
        assertTrue(video.view.peerCamera)
        assertFalse(video.view.camera)
    }

    @Test
    fun anhaltenStopptDasSendenAberNichtDieKamera() {
        talking()
        video.camera(true)
        assertTrue(video.sending)
        video.told(VideoNote(hold = true).encode())
        assertTrue(video.view.held && video.view.camera)
        assertFalse(video.sending)
        video.told(VideoNote().encode())
        assertTrue(video.sending)

        video.hold(true)
        assertTrue(video.view.holding && video.note().hold)
        video.hold(false)
        assertFalse(video.view.holding || video.note().hold)
    }

    @Test
    fun einerMobilMachtBeideKlein() {
        video.begin(camera = false)
        assertTrue(video.view.small, "Netz des anderen unbekannt")
        talking()
        assertFalse(video.view.small)
        video.told(VideoNote(mobile = true).encode())
        assertTrue(video.view.small)
        assertFalse(video.view.mobile)
    }

    @Test
    fun netzwechselMachtKleinUndWiederGross() {
        talking()
        video.mobile(true)
        assertTrue(video.view.small && video.view.mobile && video.note().mobile)
        video.mobile(false)
        assertFalse(video.view.small || video.view.mobile || video.note().mobile)
        // Das Netz gehört zum Handy, nicht zum Anruf.
        video.mobile(true)
        video.begin(camera = false)
        assertTrue(video.view.mobile && video.note().mobile)
    }

    /** Ob das Gegenüber Video kann, steht schon in Angebot und Antwort. Langsam ist kein Nein. */
    @Test
    fun spaeteNachrichtSchaltetDieKameraNichtAus() {
        video.screen(visible = true, unlocked = true)
        video.begin(camera = true)
        video.connected()
        time += 60_000
        video.tick()
        assertEquals(Support.UNKNOWN, video.view.support)
        assertTrue(video.view.camera)
    }

    @Test
    fun wunschVomWaehlenVerfaelltOhneBildschirm() {
        video.begin(camera = true)
        time += 9_999
        video.tick()
        time += 1
        video.tick()
        video.screen(visible = true, unlocked = true)
        assertFalse(video.view.camera)
        video.camera(true)
        assertTrue(video.view.camera)
    }

    @Test
    fun ohneBildkanalSofortKeinVideo() {
        video.screen(visible = true, unlocked = true)
        video.begin(camera = false)
        video.refused()
        assertEquals(Support.NO, video.view.support)
        video.camera(true)
        assertFalse(video.view.camera)
    }

    @Test
    fun unsinnImKanalAendertNichts() {
        talking()
        val before = video.view
        for (text in listOf("", "x", "[]", "null", "{\"camera\":\"vielleicht\"}", "{\"camera\":true,\"x\":\"" + "a".repeat(256) + "\"}")) {
            video.told(text)
            assertEquals(before, video.view, text)
        }
        video.told("{\"camera\":true,\"neu\":7}")
        assertTrue(video.view.peerCamera, "Unbekanntes aus neueren Versionen stört nicht")
    }

    @Test
    fun kameraWegMeldetSichUndTonLaeuftWeiter() {
        talking()
        video.camera(true)
        video.lost()
        assertTrue(video.view.cameraFailed)
        assertFalse(video.view.camera || video.sending)
        video.camera(true)
        assertTrue(video.view.camera)
        assertFalse(video.view.cameraFailed)
    }

    @Test
    fun gleichzeitigesUmschaltenZeigtBeide() {
        talking()
        video.camera(true)
        video.told(VideoNote(camera = true).encode())
        assertTrue(video.view.camera && video.view.peerCamera && video.sending)
    }

    @Test
    fun andereLeitungBehaeltNurDieEigeneKamera() {
        talking()
        video.camera(true)
        video.told(VideoNote(camera = true, hold = true).encode())
        video.line()
        assertTrue(video.view.camera)
        assertFalse(video.view.peerCamera || video.view.held || video.sending)
        assertEquals(Support.UNKNOWN, video.view.support)
    }

    @Test
    fun nachDemEndeIstAllesAus() {
        talking()
        video.camera(true)
        video.end()
        assertFalse(video.view.camera || video.sending)
        video.camera(true)
        assertFalse(video.view.camera, "ohne Anruf keine Kamera")
    }

    @Test
    fun ohneBlickAufDenAnrufSollKeinBildKommen() {
        val video = CallVideo { 0 }
        video.begin(camera = false)
        video.screen(visible = true, unlocked = true)
        assertFalse(video.note().hold)
        video.screen(visible = false, unlocked = true)
        assertTrue(video.note().hold)
        assertFalse(video.view.holding, "Zurück im Anruf geht es von selbst weiter")
        video.screen(visible = true, unlocked = true)
        assertFalse(video.note().hold)
    }
}
