package de.kumpelfunk.app.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class WelcomeScreenTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)
    private val container = testContainer(FakeServerApi(), registeredAs = null).also { it.settings.consented = false }

    @After
    fun closeScreen() = screen.close()

    @Test
    fun ohneBeideHaekchenGehtEsNichtWeiter() {
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.await("Weiter")
        val next = compose.onNodeWithText("Weiter")
        next.assertIsNotEnabled()
        compose.onNodeWithTag("age").press()
        next.assertIsNotEnabled()
        compose.onNodeWithTag("terms").press()
        next.assertIsEnabled()
        assertFalse(container.settings.consented)
        next.performClick()
        compose.await("Loslegen")
        assertTrue(container.settings.consented)
    }
}
