package de.kumpelfunk.app.data

import de.kumpelfunk.core.status.OwnStatus
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class OwnStatusTest {
    private val now = 1_000_000_000_000
    private val hour = 3_600_000L

    @Test
    fun ohneNichtStoerenGiltDieAuswahl() {
        for (choice in listOf(OwnStatus.AUTO, OwnStatus.AWAY)) {
            assertEquals(StatusNow(choice), statusNow(choice, 0, now))
            assertEquals(StatusNow(choice), statusNow(choice, now, now))
            assertEquals(StatusNow(choice), statusNow(choice, now - hour, now))
        }
    }

    @Test
    fun nichtStoerenNenntDieRestdauer() {
        assertEquals(StatusNow(OwnStatus.QUIET, 60), statusNow(OwnStatus.AUTO, now + hour, now))
        assertEquals(StatusNow(OwnStatus.QUIET, 480), statusNow(OwnStatus.AWAY, now + 8 * hour, now))
        assertEquals(StatusNow(OwnStatus.QUIET, 1), statusNow(OwnStatus.AUTO, now + 1, now))
        assertEquals(StatusNow(OwnStatus.QUIET), statusNow(OwnStatus.AUTO, Long.MAX_VALUE, now))
    }

    @Test
    fun verstellteUhrErgibtNieUnsinnigeMinuten() {
        val until = now + hour
        for (shift in -30L * 24..30L * 24) for (extra in listOf(-1L, 0L, 1L)) {
            val minutes = statusNow(OwnStatus.AUTO, until, now + shift * hour + extra).minutes ?: continue
            assertTrue(minutes in 1..485, "$shift h: $minutes")
        }
    }

    private suspend fun eventually(condition: () -> Boolean) = withTimeout(5_000) { while (!condition()) delay(5) }

    /** Läuft nur, wenn der Test es will. Mit der echten Uhr war unter Last manchmal schon alles abgelaufen, bevor es begann. */
    @Volatile private var time = now

    private fun following(choice: StateFlow<OwnStatus>, quiet: QuietEnd, block: suspend CoroutineScope.(List<StatusNow>) -> Unit) = runBlocking {
        val told = CopyOnWriteArrayList<StatusNow>()
        val job = launch(Dispatchers.Default) { followStatus(choice, quiet, { time }) { told += it } }
        block(told)
        job.cancelAndJoin()
    }

    @Test
    fun nachAblaufGiltWiederDieVorigeAuswahl() {
        val quiet = QuietEnd(now + 300) { }
        following(MutableStateFlow(OwnStatus.AWAY), quiet) { told ->
            eventually { told.lastOrNull()?.status == OwnStatus.QUIET }
            time = now + 300
            eventually { told.last() == StatusNow(OwnStatus.AWAY) }
            assertEquals(0, quiet.until.value)
        }
    }

    @Test
    fun ausschaltenHoltDieVorigeAuswahlZurueck() {
        val quiet = QuietEnd(Long.MAX_VALUE) { }
        following(MutableStateFlow(OwnStatus.AWAY), quiet) { told ->
            eventually { told.lastOrNull() == StatusNow(OwnStatus.QUIET) }
            quiet.set(0)
            eventually { told.last() == StatusNow(OwnStatus.AWAY) }
        }
    }

    /**
     * Wer von „Nicht stören“ zu „Abwesend“ wechselt, darf nicht kurz als „Automatisch“ gelten, sonst ginge „online“ hinaus.
     * Hier fällt der Wechsel genau in den Augenblick, in dem die Auswahl gelesen wird.
     */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    @Test
    fun wechselZeigtNieDieAlteAuswahl() {
        val real = MutableStateFlow(OwnStatus.AUTO)
        val quiet = QuietEnd(Long.MAX_VALUE) { }
        val choice = object : StateFlow<OwnStatus> by real {
            override val value: OwnStatus get() = real.value.also {
                real.value = OwnStatus.AWAY
                quiet.set(0)
            }
        }
        following(choice, quiet) { told ->
            eventually { told.lastOrNull() == StatusNow(OwnStatus.AWAY) }
            assertTrue(told.none { it.status == OwnStatus.AUTO }, "$told")
        }
    }
}
