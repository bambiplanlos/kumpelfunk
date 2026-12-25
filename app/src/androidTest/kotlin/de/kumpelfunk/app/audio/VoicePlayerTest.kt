package de.kumpelfunk.app.audio

import android.os.Looper
import android.os.Handler
import android.media.AudioFocusRequest
import android.media.AudioManager
import java.util.concurrent.CopyOnWriteArrayList
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.audio.VoicePlayer.State
import de.kumpelfunk.app.ui.WAIT
import de.kumpelfunk.app.ui.silence
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Der echte Abspieler ohne Oberfläche. */
class VoicePlayerTest {
    private val models = ViewModelStore()
    private lateinit var player: VoicePlayer
    private val app = SpyApplication(ApplicationProvider.getApplicationContext())
    private val loads = AtomicInteger()

    @Before
    fun createPlayer() = main {
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        player = ViewModelProvider(models, factory)[VoicePlayer::class.java]
    }

    @After
    fun stopPlayer() = main { models.clear() }

    /** Hier drin nichts prüfen: Ein Fehler im Hauptthread beendet die ganze App. */
    private fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)

    private fun toggle(audio: ByteArray) = main { player.toggle(KEY) { loads.incrementAndGet(); audio } }

    /** Gibt den Zustand gleich nach dem Spulen zurück, bevor etwas geladen sein kann. */
    private fun seek(part: Float, claimedMillis: Int, audio: ByteArray): State {
        lateinit var first: State
        main {
            player.seek(KEY, part, claimedMillis) { loads.incrementAndGet(); audio }
            first = player.state.value
        }
        return first
    }

    private fun await(what: String, limit: Long = WAIT, condition: (State) -> Boolean): State {
        val end = SystemClock.elapsedRealtime() + limit
        while (true) {
            val state = player.state.value
            if (condition(state)) return state
            if (SystemClock.elapsedRealtime() > end) throw AssertionError("$what: nicht erreicht, zuletzt $state")
            Thread.sleep(10)
        }
    }

    private fun awaitLoaded() = await("geladen") { it.durationMillis > 0 }
    private fun awaitRunning() = await("spielt") { it.playing && it.durationMillis > 0 }
    private fun awaitPaused() = await("angehalten") { !it.playing && it.durationMillis > 0 }
    private fun awaitEnd() = await("zu Ende") { it == State() }

    private fun assertNear(millis: Int, state: State) =
        assertTrue(abs(state.positionMillis - millis) <= TOLERANCE, "erwartet etwa $millis: $state")

    /** Eine Weile angehalten an derselben Stelle. Die Stelle verrät es auch, wenn nur der Knopf angehalten aussieht. */
    private fun assertStaysAt(millis: Int, during: Long = 1_000) {
        val end = SystemClock.elapsedRealtime() + during
        while (SystemClock.elapsedRealtime() < end) {
            val state = player.state.value
            assertFalse(state.playing, "$state")
            assertNear(millis, state)
            Thread.sleep(20)
        }
    }

    @Test
    fun spulenVorDemStartBleibtStill() {
        val audio = silence(4_000)
        assertEquals(State(KEY, playing = false, positionMillis = 2_000), seek(.5f, 4_000, audio))
        awaitLoaded()
        assertStaysAt(2_000)
        toggle(audio)
        assertNear(2_000, awaitRunning())
        await("läuft weiter") { it.positionMillis > 2_000 + 2 * TOLERANCE }
        awaitEnd()
        assertEquals(1, loads.get())
    }

    @Test
    fun spulenWaehrendDesLadens() {
        val gate = CompletableDeferred<ByteArray>()
        main { player.toggle(KEY) { gate.await() } }
        val waiting = seek(.5f, 6_000, ByteArray(0))
        assertEquals(State(KEY, playing = true, positionMillis = 3_000), waiting)
        gate.complete(silence(6_000))
        assertNear(3_000, awaitRunning())
        await("läuft weiter") { it.positionMillis > 3_000 + 2 * TOLERANCE }
        assertEquals(0, loads.get(), "Es lädt schon, ein zweites Mal wäre zu viel")
    }

    @Test
    fun spulenAngehaltenBleibtAngehalten() {
        val audio = silence(4_000)
        toggle(audio)
        awaitRunning()
        toggle(audio)
        awaitPaused()
        seek(.75f, 4_000, audio)
        assertStaysAt(3_000)
        // Auch zurück.
        seek(.25f, 4_000, audio)
        assertStaysAt(1_000)
        assertEquals(1, loads.get())
    }

    @Test
    fun spulenAnsEndeEndetSauber() {
        // So lang, dass sie in der Wartezeit nicht von allein fertig wird.
        val audio = silence(20_000)
        toggle(audio)
        awaitRunning()
        seek(1f, 20_000, audio)
        awaitEnd()

        // Angehalten ans Ende gespult, dann abgespielt.
        seek(1f, 20_000, audio)
        awaitLoaded()
        assertStaysAt(20_000)
        toggle(audio)
        awaitEnd()
    }

    @Test
    fun tempoAngehaltenSpieltNichtLos() {
        val audio = silence(4_000)
        toggle(audio)
        awaitRunning()
        toggle(audio)
        val stopped = awaitPaused()
        main { player.speed = 2f }
        assertStaysAt(stopped.positionMillis)
        // Spulen weckt die angehaltene Wiedergabe. Das neue Tempo darf sie dabei nicht starten.
        // Die Stelle wird in der Pause nicht neu gelesen, also so lange warten, dass heimlich Laufendes zu Ende wäre.
        seek(.5f, 4_000, audio)
        assertStaysAt(2_000, during = 3_000)
        toggle(audio)
        awaitRunning()
        awaitEnd()
    }

    @Test
    fun doppeltesTempoIstSchneller() {
        main { player.speed = 2f }
        toggle(silence(6_000))
        awaitRunning()
        val start = SystemClock.elapsedRealtime()
        await("zu Ende", limit = 10_000) { it == State() }
        val took = SystemClock.elapsedRealtime() - start
        // Rechnerisch 3 Sekunden. Viel weniger hieße, dass etwas fehlt.
        assertTrue(took in 2_000..4_900, "$took ms")
    }

    @Test
    fun falscheDauerVomAbsenderZaehltNurBisZumLaden() {
        val audio = silence(2_000)
        assertEquals(150_000, seek(.5f, 300_000, audio).positionMillis)
        val loaded = awaitLoaded()
        assertTrue(abs(loaded.durationMillis - 2_000) <= TOLERANCE, "$loaded")
        assertStaysAt(1_000)
        toggle(audio)
        awaitRunning()
        awaitEnd()
    }

    @Test
    fun knopfReagiertSchonBeimLaden() {
        val gate = CompletableDeferred<ByteArray>()
        main { player.seek(KEY, .5f, 4_000) { gate.await() } }
        assertFalse(player.state.value.playing)
        toggle(ByteArray(0))
        assertTrue(player.state.value.playing)
        toggle(ByteArray(0))
        assertFalse(player.state.value.playing)
        gate.complete(silence(4_000))
        awaitLoaded()
        assertStaysAt(2_000)
    }

    @Test
    fun naechsteNachrichtWirdNichtVonDerAltenUeberschrieben() {
        toggle(silence(4_000))
        main { player.toggle("bob|false|2") { silence(4_000) } }
        val end = SystemClock.elapsedRealtime() + 1_000
        while (SystemClock.elapsedRealtime() < end) {
            val state = player.state.value
            assertEquals("bob|false|2" to null, state.key to state.error)
            Thread.sleep(5)
        }
    }

    @Test
    fun fehlerDerAltenNachrichtTrifftNichtDieNeue() {
        val gate = CompletableDeferred<Unit>()
        main { player.toggle(KEY) { withContext(NonCancellable) { gate.await() }; throw IOException() } }
        // Erst muss das Laden begonnen haben, sonst wird es gar nicht mehr ausgeführt.
        Thread.sleep(300)
        main { player.toggle("bob|false|2") { awaitCancellation() } }
        gate.complete(Unit)
        val end = SystemClock.elapsedRealtime() + 1_000
        while (SystemClock.elapsedRealtime() < end) assertEquals(State("bob|false|2", playing = true), player.state.value)
    }

    @Test
    fun andererTonHaeltAnUndDarfInDerPauseWeiterspielen() {
        val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AudioManager::class.java)
        val changes = CopyOnWriteArrayList<Int>()
        val music = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setOnAudioFocusChangeListener({ changes += it }, Handler(Looper.getMainLooper())).build()
        fun awaitChange(change: Int) = await("Tonfokus $change, bisher $changes") { changes.lastOrNull() == change }
        try {
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, manager.requestAudioFocus(music))
            val audio = silence(20_000)
            toggle(audio)
            awaitRunning()
            awaitChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            main { player.pause() }
            awaitChange(AudioManager.AUDIOFOCUS_GAIN)
            // Weiter, dann beginnt andere Musik.
            toggle(audio)
            awaitChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            manager.requestAudioFocus(music)
            awaitPaused()
        } finally {
            manager.abandonAudioFocusRequest(music)
        }
    }

    @Test
    fun kopfhoererAbHaeltAn() {
        toggle(silence(4_000))
        awaitRunning()
        main { app.unplug() }
        assertStaysAt(awaitPaused().positionMillis)
    }

    @Test
    fun kopfhoererAbBeimLadenHaeltAn() {
        val gate = CompletableDeferred<ByteArray>()
        main { player.toggle(KEY) { gate.await() } }
        main { app.unplug() }
        gate.complete(silence(4_000))
        awaitLoaded()
        assertStaysAt(0)
    }

    @Test
    fun beendenGibtAllesFrei() {
        toggle(silence(4_000))
        awaitRunning()
        main { player.stop() }
        val end = SystemClock.elapsedRealtime() + 500
        while (SystemClock.elapsedRealtime() < end) assertEquals(State(), player.state.value)
        assertTrue(app.receivers.isEmpty())
    }

    /** Die echte Meldung „Kopfhörer ab“ darf nur Android senden, deshalb merkt sich diese App, wer darauf wartet. */
    private class SpyApplication(base: Context) : Application() {
        val receivers = CopyOnWriteArrayList<BroadcastReceiver>()

        init { attachBaseContext(base) }

        fun unplug() = receivers.forEach { it.onReceive(this, Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)) }

        private fun note(receiver: BroadcastReceiver?, filter: IntentFilter) {
            if (filter.hasAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)) receivers += receiver!!
        }

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter, permission: String?, handler: Handler?): Intent? {
            note(receiver, filter)
            return super.registerReceiver(receiver, filter, permission, handler)
        }

        override fun registerReceiver(
            receiver: BroadcastReceiver?, filter: IntentFilter, permission: String?, handler: Handler?, flags: Int,
        ): Intent? {
            note(receiver, filter)
            return super.registerReceiver(receiver, filter, permission, handler, flags)
        }

        override fun unregisterReceiver(receiver: BroadcastReceiver) {
            receivers -= receiver
            super.unregisterReceiver(receiver)
        }
    }

    private companion object {
        const val KEY = "bob|false|1"
        const val TOLERANCE = 250
    }
}
