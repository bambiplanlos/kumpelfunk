package de.kumpelfunk.app.data

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

class SearchFlowTest {
    private val changes = MutableStateFlow(0)
    private val found = CopyOnWriteArrayList<Int>()

    @Test
    fun schnelleAenderungenWerdenZusammengefasst() = runBlocking {
        val run = launch { searchRuns(changes, { changes.value }, pause = 500) { changes.value }.collect { found += it } }
        delay(50)
        assertEquals(listOf(0), found.toList(), "die erste Suche wartet nicht")
        repeat(20) { changes.value++; delay(5) }
        delay(900)
        run.cancel()
        assertTrue(found.size <= 3, "gesucht: $found")
        assertEquals(20, found.last(), "der letzte Stand kommt an")
    }

    @Test
    fun ohneNeuenStandWirdNichtGesucht() = runBlocking {
        var stamp = "alt"
        var searches = 0
        val run = launch { searchRuns(changes, { stamp }, pause = 20) { ++searches }.collect {} }
        delay(100)
        changes.value++
        delay(100)
        assertEquals(1, searches)
        stamp = "neu"
        changes.value++
        delay(100)
        run.cancel()
        assertEquals(2, searches)
    }

    /** So sucht die App. Der Flow darf dabei nicht abbrechen, auch nicht bei weiteren Änderungen. */
    @Test
    fun suchtImHintergrundUndLiefertDemZuhoerer() = runBlocking {
        val here = Thread.currentThread()
        val seen = CopyOnWriteArrayList<Pair<Thread, Thread>>()
        val run = launch {
            searchRuns(changes, { changes.value }, pause = 20) { Thread.currentThread() }.flowOn(Dispatchers.IO)
                .collect { seen += it to Thread.currentThread() }
        }
        withTimeout(5_000) {
            while (seen.isEmpty()) delay(5)
            changes.value++
            while (seen.size < 2) delay(5)
        }
        run.cancel()
        assertTrue(seen.all { (search, listener) -> search != here && listener == here }, "$seen")
    }
}
