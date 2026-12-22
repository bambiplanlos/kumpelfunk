package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.Wallpaper
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test

fun plainJpeg(color: Int, width: Int = 60, height: Int = 90): ByteArray = ByteArrayOutputStream().also {
    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, it)
}.toByteArray()

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class WallpaperTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)
    private val container = testContainer(FakeServerApi())
    private val walls get() = container.wallpapers
    private val group = Group("gruppe-0123456789", "Runde", listOf("anna", "bob"), "bob", 1)

    @After
    fun closeScreen() = screen.close()

    private fun show() {
        container.store.saveContact(Contact("bob"))
        container.store.saveMessage(message("1", "hallo", MessageState.RECEIVED))
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("bob")
    }

    private fun choose(name: String) {
        // performScrollToNode() blättert in dieser Leiste endlos hin und her.
        val back = name == "Wie alle Chats"
        var swipes = 0
        while (compose.onAllNodesWithText(name).fetchSemanticsNodes().isEmpty() || !compose.onNodeWithText(name).isDisplayed()) {
            assertTrue(swipes++ < 15, "$name nicht gefunden")
            compose.onNodeWithTag("choices").performTouchInput {
                if (back) swipeRight(width * .3f, width * .7f) else swipeLeft(width * .7f, width * .3f)
            }
        }
        compose.onNodeWithText(name).press()
        compose.onNodeWithText(name).assertIsSelected()
    }

    private fun apply() = compose.onNodeWithText("Übernehmen").press()
    private fun awaitPreview(background: ChatBackground) =
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("wallpaper/$background").fetchSemanticsNodes().isNotEmpty() }

    /** Farbe am linken Rand des Verlaufs, wo keine Blase liegt. */
    private fun edge(tag: String): Int = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap().let { it.getPixel(2, it.height / 3) }

    @Test
    fun fuerAlleUndFuerEinenChat() {
        show()
        compose.onNodeWithTag("tab/settings").performClick()
        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.PLAIN)
        compose.onNodeWithText("Übernehmen").assertIsNotEnabled()
        choose("Wald")
        awaitPreview(ChatBackground.FOREST)
        assertTrue(walls.chosen.value.isEmpty(), "Vor dem Übernehmen gilt nichts")
        apply()
        compose.await("Aussehen")
        assertEquals(Wallpaper(ChatBackground.FOREST), walls.of("bob"))

        compose.onNodeWithTag("tab/chats").performClick()
        compose.onNodeWithText("bob").performClick()
        compose.await("hallo")
        compose.onNodeWithText("bob").performClick()
        compose.await("Chat-Hintergrund")
        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.FOREST)
        compose.onNodeWithText("Wie alle Chats").assertIsSelected()
        choose("Sterne")
        apply()
        compose.await("Kontakt blockieren")
        assertEquals(ChatBackground.STARS, walls.of("bob").background)
        assertEquals(ChatBackground.FOREST, walls.of("eve").background)

        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.STARS)
        choose("Wie alle Chats")
        awaitPreview(ChatBackground.FOREST)
        apply()
        compose.await("Kontakt blockieren")
        assertEquals(ChatBackground.FOREST, walls.of("bob").background)
    }

    @Test
    fun zurueckVerwirftDieAuswahl() {
        show()
        compose.onNodeWithTag("tab/settings").performClick()
        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.PLAIN)
        choose("Berge")
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Aussehen")
        assertTrue(walls.chosen.value.isEmpty())
        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.PLAIN)
    }

    @Test
    fun fotoErscheintUndWirdAbgedunkelt() {
        walls.set(null, Wallpaper(ChatBackground.PHOTO, dim = 0), plainJpeg(Color.RED))
        val photo = walls.of(null).photo
        show()
        compose.onNodeWithTag("tab/settings").performClick()
        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.PHOTO)
        compose.waitUntil(WAIT) { Color.red(edge("wallpaper/PHOTO")) > 230 && Color.green(edge("wallpaper/PHOTO")) < 30 }
        compose.onNodeWithTag("dim").performSemanticsAction(SemanticsActions.SetProgress) { it(50f) }
        apply()
        compose.await("Aussehen")
        assertEquals(Wallpaper(ChatBackground.PHOTO, photo, 50), walls.of(null))
        compose.onNodeWithTag("tab/chats").performClick()
        compose.onNodeWithText("bob").performClick()
        compose.await("hallo")
        compose.waitUntil(WAIT) { Color.red(edge("messages")) in 110..145 && Color.green(edge("messages")) < 20 }
    }

    @Test
    fun fotoFehltOderIstKaputt() {
        walls.set(null, Wallpaper(ChatBackground.PHOTO), "kein Bild".toByteArray())
        show()
        compose.onNodeWithText("bob").performClick()
        compose.await("hallo")
    }

    @Test
    fun geloeschteGruppeUndNeuesKontoLassenNichtsZurueck() {
        container.store.saveGroup(group.copy(status = GroupStatus.LEFT))
        walls.set(group.chat, Wallpaper(ChatBackground.PHOTO), plainJpeg(Color.RED))
        walls.set("bob", Wallpaper(ChatBackground.LAKE))
        container.deleteChat("bob")
        assertEquals(ChatBackground.LAKE, walls.of("bob").background)
        val photo = walls.of(group.chat).photo!!
        container.deleteChat(group.chat)
        assertEquals(setOf("bob"), walls.chosen.value.keys)
        assertNull(container.wallpapers.load(photo))
        container.resetAccount()
        assertTrue(walls.chosen.value.isEmpty())
    }

    @Test
    fun profilbildErscheintUndLaesstSichEntfernen() {
        container.store.savePicture("bob", plainJpeg(Color.GREEN))
        container.client.setPicture(plainJpeg(Color.RED))
        show()
        fun shows(red: Boolean) = compose.onNodeWithTag(if (red) "avatar/anna" else "avatar/bob", useUnmergedTree = true)
            .captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 2, it.height / 2) }
            .let { if (red) Color.red(it) > 230 && Color.green(it) < 30 else Color.green(it) > 230 && Color.red(it) < 30 }
        compose.waitUntil(WAIT) { shows(red = false) }
        compose.onNodeWithTag("tab/settings").performClick()
        compose.await("Bild entfernen")
        compose.waitUntil(WAIT) { shows(red = true) }
        compose.onNodeWithText("Bild entfernen").press()
        compose.onNodeWithTag("confirm").performClick()
        compose.waitUntil(WAIT) { compose.count("Bild entfernen") == 0 }
        assertNull(container.store.picture("anna"))
        assertTrue(!shows(red = true))
    }
}
