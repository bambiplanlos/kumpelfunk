package de.kumpelfunk.app.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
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
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.ThemeMode
import de.kumpelfunk.app.data.Wallpaper
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Rule
import org.junit.Test
import de.kumpelfunk.app.data.Wallpapers

fun plainJpeg(color: Int, width: Int = 60, height: Int = 90): ByteArray = ByteArrayOutputStream().also {
    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, it)
}.toByteArray()

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class WallpaperTest {
    @get:Rule
    val compose = createComposeRule(testContext())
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
        val back = name == "Wie alle Chats" || name == "Schlicht"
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
        compose.openSettings(SettingsPage.APPEARANCE)
        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.PLAIN)
        compose.onNodeWithText("Übernehmen").assertIsNotEnabled()
        choose("Wald")
        awaitPreview(ChatBackground.FOREST)
        assertTrue(walls.chosen.value.isEmpty(), "Vor dem Übernehmen gilt nichts")
        apply()
        compose.await("Aussehen")
        assertEquals(Wallpaper(ChatBackground.FOREST), walls.of("bob"))
        compose.back()

        compose.onNodeWithTag("tab/chats").performClick()
        compose.await("bob")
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
    fun appHintergrundNurAufDenHauptseiten() {
        walls.set(Wallpapers.APP, Wallpaper(ChatBackground.PHOTO, dim = 40), plainJpeg(Color.GREEN))
        val photo = walls.of(Wallpapers.APP).photo!!
        show()
        fun green() = compose.onNodeWithTag("backdrop").captureToImage().asAndroidBitmap()
            .let { it.getPixel(it.width / 2, it.height * 6 / 10) }.let { Color.green(it) > Color.red(it) + 80 }
        compose.waitUntil(WAIT) { green() }
        for (tab in listOf("contacts", "settings")) {
            compose.onNodeWithTag("tab/$tab").performClick()
            compose.onNodeWithTag("backdrop").assertExists()
        }
        compose.openPage(SettingsPage.APPEARANCE)
        compose.onNodeWithText("App-Hintergrund").press()
        awaitPreview(ChatBackground.PHOTO)
        compose.onNodeWithTag("backdrop").assertDoesNotExist()
        assertEquals(0, compose.count("Wie alle Chats"))
        choose("Sterne")
        apply()
        compose.await("Aussehen")
        assertEquals(Wallpaper(ChatBackground.STARS), walls.of(Wallpapers.APP))
        assertTrue(photo !in walls.export())
        assertEquals(ChatBackground.PLAIN, walls.of("bob").background)
        assertEquals(ChatBackground.PLAIN, walls.of(null).background)

        compose.onNodeWithText("App-Hintergrund").press()
        awaitPreview(ChatBackground.STARS)
        choose("Schlicht")
        apply()
        compose.await("Aussehen")
        compose.back()
        compose.onNodeWithTag("settings/APPEARANCE").assertExists()
        compose.onNodeWithTag("backdrop").assertDoesNotExist()
        assertTrue(walls.chosen.value.isEmpty())
    }

    @Test
    fun appHintergrundKommtMitInDieSicherung() {
        walls.set(Wallpapers.APP, Wallpaper(ChatBackground.PHOTO, dim = 70), plainJpeg(Color.GREEN))
        val other = testContainer(FakeServerApi()).wallpapers
        other.import(walls.export())
        assertEquals(walls.of(Wallpapers.APP), other.of(Wallpapers.APP))
        assertTrue(other.load(other.of(Wallpapers.APP).photo!!) != null)
    }

    @Test
    fun zurueckVerwirftDieAuswahl() {
        show()
        compose.openSettings(SettingsPage.APPEARANCE)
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
        compose.openSettings(SettingsPage.APPEARANCE)
        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.PHOTO)
        compose.waitUntil(WAIT) { Color.red(edge("wallpaper/PHOTO")) > 230 && Color.green(edge("wallpaper/PHOTO")) < 30 }
        compose.onNodeWithTag("dim").performSemanticsAction(SemanticsActions.SetProgress) { it(50f) }
        apply()
        compose.await("Aussehen")
        assertEquals(Wallpaper(ChatBackground.PHOTO, photo, 50), walls.of(null))
        compose.back()
        compose.onNodeWithTag("tab/chats").performClick()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.await("hallo")
        compose.waitUntil(WAIT) { Color.red(edge("messages")) in 110..145 && Color.green(edge("messages")) < 20 }
    }

    @Test
    fun durchsichtigkeitGiltErstNachDemUebernehmen() {
        walls.set(Wallpapers.APP, Wallpaper(ChatBackground.FOREST))
        show()
        compose.openSettings(SettingsPage.APPEARANCE)
        compose.onNodeWithText("App-Hintergrund").press()
        awaitPreview(ChatBackground.FOREST)
        compose.onNodeWithTag("clear").assertDoesNotExist()
        compose.back()
        compose.await("Aussehen")
        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.PLAIN)
        compose.onNodeWithTag("clear").assertDoesNotExist()
        choose("Getönt")
        compose.onNodeWithTag("clear").assertDoesNotExist()
        choose("Förderturm")
        compose.onNodeWithTag("clear").performSemanticsAction(SemanticsActions.SetProgress) { it(12f) }
        compose.waitForIdle()
        assertNull(walls.chosen.value[Wallpapers.ALL], "Vor dem Übernehmen gilt nichts")
        apply()
        compose.await("Aussehen")
        assertEquals(Wallpaper(ChatBackground.MINE, clear = 12), walls.of(null))
        assertEquals(12, walls.of("bob").clear, "Ohne eigenen Hintergrund gilt der allgemeine")
        compose.back()

        compose.onNodeWithTag("tab/chats").performClick()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.await("hallo")
        compose.onNodeWithText("bob").performClick()
        compose.await("Chat-Hintergrund")
        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.MINE)
        compose.onNodeWithText("Wie alle Chats").assertIsSelected()
        compose.onNodeWithTag("clear").assertDoesNotExist()
    }

    @Test
    fun reglerZeigtWasWirklichGilt() {
        val stored = Wallpaper(ChatBackground.STARS, clear = 60)
        walls.set(null, stored)
        val dark = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val limits = clearLimits(AppStyle.SEAM, colorScheme(Accent.COPPER, dark, AppStyle.SEAM), ChatBackground.STARS)
        assertTrue(limits.plain < 60, "Der Wert soll über der Grenze ohne Schein liegen")
        show()
        compose.openSettings(SettingsPage.APPEARANCE)
        compose.onNodeWithText("Chat-Hintergrund").press()
        awaitPreview(ChatBackground.STARS)
        val slider = compose.onNodeWithTag("clear").fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        compose.onNodeWithTag("clear").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "60 %"))
        assertEquals(60f to 90f, slider.current to slider.range.endInclusive)
        compose.onNodeWithText("Übernehmen").assertIsNotEnabled()
        assertEquals(stored, walls.of(null), "Ansehen ändert nichts")
    }

    /**
     * Vor einem roten Foto bei 90 %: Gleich neben der Schrift muss fast die deckende Blasenfarbe liegen. Am PC nachgerechnet bleibt
     * mit nur einem Durchgang ein Abstand von etwa 100, ohne Schein von 187, mit allen Durchgängen unter 40.
     */
    @Test
    fun beiNeunzigProzentHatJedeSchriftIhrenSchein() {
        container.settings.setThemeMode(ThemeMode.DARK)
        container.store.saveGroup(group)
        walls.set(group.chat, Wallpaper(ChatBackground.PHOTO, clear = Wallpapers.MAX_CLEAR), plainJpeg(Color.RED))
        val sent = message("9", null, MessageState.RECEIVED, chat = group.chat, time = 5_000)
            .copy(content = Content.Text("Glück auf", replyTo = "fehlt"), sender = "anna")
        container.store.saveMessage(sent)
        show()
        compose.onNodeWithText("Runde").performClick()
        compose.await("Glück auf")
        compose.waitUntil(WAIT) { Color.red(edge("messages")) > 230 && Color.green(edge("messages")) < 30 }
        compose.waitForIdle()
        val solid = incomingBubble(colorScheme(Accent.COPPER, true, AppStyle.SEAM)).toArgb()
        val list = compose.onNodeWithTag("messages")
        val origin = list.fetchSemanticsNode().boundsInRoot
        val image = list.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        val clock = clockText(InstrumentationRegistry.getInstrumentation().targetContext, sent.timestamp)
        for (text in listOf("anna", "Nachricht nicht mehr da", "Glück auf", clock)) {
            val box = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag("messages")), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val away = buildList {
                for (y in (box.top - origin.top).toInt() until (box.bottom - origin.top).toInt()) for (x in (box.left - origin.left).toInt() until (box.right - origin.left).toInt()) {
                    val pixel = image.getPixel(x, y)
                    add(maxOf(abs(Color.red(pixel) - Color.red(solid)), abs(Color.green(pixel) - Color.green(solid)), abs(Color.blue(pixel) - Color.blue(solid))))
                }
            }.sorted()
            assertTrue(away[4] < 60, "$text: kein kräftiger Schein, Abstand ${away[4]}")
        }
    }

    /** Links neben dem Text, noch in der Blase: wie viel vom roten Foto zu sehen ist. */
    private fun redBeside(text: String): Int {
        val list = compose.onNodeWithTag("messages")
        val area = list.fetchSemanticsNode().boundsInRoot
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val x = node.boundsInRoot.left - area.left - 6 * node.layoutInfo.density.density
        val color = list.captureToImage().asAndroidBitmap().getPixel(x.toInt(), (node.boundsInRoot.center.y - area.top).toInt())
        return Color.red(color) - Color.green(color)
    }

    @Test
    fun nurBlasenOhneFehlerLassenDasBildDurch() {
        val lost = "Dieses Bild ist nicht mehr verfügbar."
        walls.set("bob", Wallpaper(ChatBackground.PHOTO, clear = 0), plainJpeg(Color.RED))
        container.store.saveContact(Contact("bob"))
        container.store.saveMessage(
            message("2", null, MessageState.RECEIVED, time = 2_000).copy(content = Content.Image("b".repeat(43), ByteArray(32), ByteArray(32), 1, 40, 20)),
        )
        container.store.saveMessage(message("3", "kaputt", MessageState.NOT_DELIVERED, time = 3_000))
        show()
        compose.onNodeWithText("bob").performClick()
        for (text in listOf("hallo", lost, "kaputt")) compose.await(text)
        compose.waitUntil(WAIT) { Color.red(edge("messages")) > 230 && Color.green(edge("messages")) < 30 }
        val before = listOf("hallo", lost, "kaputt").associateWith(::redBeside)
        walls.set("bob", walls.of("bob").copy(clear = Wallpapers.MAX_CLEAR))
        compose.waitUntil(WAIT) { redBeside("hallo") > before.getValue("hallo") + 15 }
        compose.waitForIdle()
        for (text in listOf(lost, "kaputt")) assertTrue(abs(redBeside(text) - before.getValue(text)) <= 3, "$text: Mit einem Fehler bleibt die Blase deckend")
    }

    /** Mit Foto steht am meisten auf der Seite. */
    private fun everythingFits(height: Int, fontScale: Float = 1f) {
        walls.set(null, Wallpaper(ChatBackground.PHOTO), plainJpeg(Color.RED))
        val size = DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, height.dp)) then DeviceConfigurationOverride.FontScale(fontScale)
        screen.show {
            DeviceConfigurationOverride(size) {
                KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { WallpaperScreen(container, null) {} } }
            }
        }
        awaitPreview(ChatBackground.PHOTO)
        fun whole(node: SemanticsNodeInteraction, name: String) = node.fetchSemanticsNode().let {
            assertTrue(it.size.height > 0 && it.boundsInRoot.height >= it.size.height - 1, "$name ist abgeschnitten: ${it.boundsInRoot} von ${it.size}")
        }
        whole(compose.onNodeWithText("Übernehmen"), "Übernehmen")
        for (text in listOf("Moin! Gefällt dir der Hintergrund?", "So sehen deine Nachrichten aus.")) whole(compose.onNodeWithText(text), text)
        for (tag in listOf("clear", "dim", "choices")) whole(compose.scrollTo(compose.onNodeWithTag(tag)), tag)
        whole(compose.onNodeWithText("Übernehmen"), "Übernehmen nach dem Schieben")
    }

    @Test
    fun seitePasstBei480() = everythingFits(480)

    @Test
    fun seitePasstBei520() = everythingFits(520)

    @Test
    fun seitePasstBei600() = everythingFits(600)

    @Test
    fun seitePasstMitDoppelterSchrift() = everythingFits(820, fontScale = 2f)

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
        compose.openSettings(SettingsPage.ACCOUNT)
        compose.await("Bild entfernen")
        compose.waitUntil(WAIT) { shows(red = true) }
        compose.onNodeWithText("Bild entfernen").press()
        compose.onNodeWithTag("confirm").performClick()
        compose.waitUntil(WAIT) { compose.count("Bild entfernen") == 0 }
        assertNull(container.store.picture("anna"))
        assertTrue(!shows(red = true))
    }
}
