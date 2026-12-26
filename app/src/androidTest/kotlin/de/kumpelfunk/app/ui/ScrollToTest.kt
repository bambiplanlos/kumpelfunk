package de.kumpelfunk.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Prüft die Rollhilfe selbst. Eine Einheit ist ein Pixel, damit jedes Handy dasselbe rechnet: Zeilen 100 hoch, Platz für 4,5. */
@OptIn(ExperimentalTestApi::class)
class ScrollToTest {
    @get:Rule
    val compose = createComposeRule(testContext())
    private val screen = TestScreen(compose)
    private lateinit var state: LazyListState

    @After
    fun closeScreen() = screen.close()

    /** Zeile 10 ragt zu 30 am Anfang hinaus, Zeile 14 zu 20 am Ende. Umgekehrt ist der Anfang unten. */
    private fun show(reverse: Boolean) {
        state = LazyListState(10, 30)
        screen.show {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.height(450.dp)) {
                    LazyColumn(Modifier.requiredHeight(450.dp).testTag("list"), state, reverseLayout = reverse) {
                        items(40) { BasicText("Zeile $it", Modifier.height(100.dp)) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun position() = state.firstVisibleItemIndex * 100 + state.firstVisibleItemScrollOffset

    private fun assertWhole(text: String) {
        val row = compose.onNodeWithText(text).fetchSemanticsNode()
        val list = compose.onNodeWithTag("list").fetchSemanticsNode().boundsInRoot
        assertTrue(row.placed(), "$text hat keinen Platz")
        val top = row.positionInRoot.y
        assertTrue(top >= list.top - 1 && top + row.size.height <= list.bottom + 1, "$text: $top bis ${top + row.size.height} in $list")
    }

    private fun assertPosition(expected: Int) = assertTrue(abs(position() - expected) <= 1, "Stelle ${position()} statt $expected")

    private fun fine(reverse: Boolean, row: Int, expected: Int) {
        show(reverse)
        assertPosition(1_030)
        compose.scrollTo(compose.onNodeWithText("Zeile $row"))
        assertWhole("Zeile $row")
        assertPosition(expected)
    }

    @Test fun normalZumAnfang() = fine(reverse = false, row = 10, expected = 1_000)
    @Test fun normalZumEnde() = fine(reverse = false, row = 14, expected = 1_050)
    @Test fun umgekehrtZumAnfang() = fine(reverse = true, row = 10, expected = 1_000)
    @Test fun umgekehrtZumEnde() = fine(reverse = true, row = 14, expected = 1_050)

    @Test
    fun ganzeZeileBleibtLiegen() {
        show(reverse = true)
        compose.scrollTo(compose.onNodeWithText("Zeile 12"))
        assertEquals(1_030, position())
    }

    /** Nach dem Rollen baut die Liste Zeile 15 auf Vorrat, gleich hinter dem Rand. Zu sehen ist sie erst nach dem Weiterrollen. */
    private fun prefetched(reverse: Boolean) {
        show(reverse)
        compose.scrollTo(compose.onNodeWithText("Zeile 14"))
        compose.waitUntil(WAIT) { compose.count("Zeile 15") == 1 }
        assertFalse(compose.onNodeWithText("Zeile 15").fetchSemanticsNode().placed())
        compose.scrollTo("list", "Zeile 15")
        assertWhole("Zeile 15")
    }

    @Test fun normalAufVorrat() = prefetched(reverse = false)
    @Test fun umgekehrtAufVorrat() = prefetched(reverse = true)

    private fun far(reverse: Boolean) {
        show(reverse)
        for (row in 11..39 step 7) {
            compose.scrollTo("list", "Zeile $row")
            assertWhole("Zeile $row")
        }
    }

    @Test fun normalWeitWeg() = far(reverse = false)
    @Test fun umgekehrtWeitWeg() = far(reverse = true)
}
