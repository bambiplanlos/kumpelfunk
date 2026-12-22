package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.ThemeMode
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Bilder für den Play Store mit erfundenen Chats. Läuft nur mit „-e screenshots ja“. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class StoreScreenshots {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)
    private val container by lazy { testContainer(FakeServerApi(), registeredAs = "steiger_tom") }

    @Before
    fun onlyOnRequest() = assumeTrue(InstrumentationRegistry.getArguments().getString("screenshots") == "ja")

    @After
    fun closeScreen() = screen.close()

    private fun save(name: String) {
        // Eine geänderte Einstellung kommt erst einen Moment später an.
        Thread.sleep(300)
        compose.waitForIdle()
        val dir = File(ApplicationProvider.getApplicationContext<android.content.Context>().getExternalFilesDir(null), "store").apply { mkdirs() }
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private var count = 0
    private fun say(chat: String, text: String, own: Boolean, minutesAgo: Int, read: Boolean = true) = container.store.saveMessage(
        StoredMessage(
            "s${count++}", chat, own, Content.Text(text), if (own) MessageState.DELIVERED else MessageState.RECEIVED,
            System.currentTimeMillis() - minutesAgo * 60_000L, read,
        ),
    )

    @Test
    fun aufnehmen() {
        for ((name, verified) in listOf("kathrin" to true, "opa_heinz" to false, "wandergruppe_uwe" to true, "lisa_m" to false)) {
            container.store.saveContact(Contact(name, "acc", ByteArray(33), verified))
        }
        say("lisa_m", "Danke für die Fotos!", false, 190)
        say("wandergruppe_uwe", "Treffpunkt ist um 9 am Schacht.", false, 95)
        say("opa_heinz", "Das klappt ja prima 👍", false, 42, read = false)
        say("kathrin", "Moin! Kommst du am Samstag mit zum Süßen See?", false, 14)
        say("kathrin", "Klar, bin dabei. Soll ich Kuchen mitbringen?", true, 12)
        say("kathrin", "Unbedingt! Am besten den mit Streuseln 😄", false, 9)
        say("kathrin", "Wird gemacht. Um drei an der Halde?", true, 6)
        say("kathrin", "Passt. Glück auf!", false, 3, read = false)
        val chat = container.store.messages("kathrin")
        chat.last().let { container.store.saveMessage(it.copy(content = Content.Text("Passt. Glück auf!", replyTo = chat[3].id))) }
        container.store.saveMessage(
            StoredMessage("r", "kathrin", true, Content.Reaction(chat[2].id, "❤️"), MessageState.DELIVERED, System.currentTimeMillis(), true),
        )
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("Passt. Glück auf!")
        Thread.sleep(800)
        save("1_chats")
        compose.onNodeWithText("kathrin").performClick()
        compose.await("Wird gemacht. Um drei an der Halde?")
        save("2_chat")
        compose.onNodeWithText("kathrin").performClick()
        compose.await("Sicherheit prüfen")
        save("3_kontakt")
        compose.onNodeWithText("Sicherheit prüfen").performClick()
        compose.waitUntil(WAIT) { compose.count("kathrin ist geprüft.") == 1 }
        Thread.sleep(1_000)
        save("4_pruefen")
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.onNodeWithTag("tab/settings").performClick()
        compose.await("Aussehen")
        save("5_einstellungen")
        container.settings.setThemeMode(ThemeMode.DARK)
        save("6_einstellungen_dunkel")
        compose.onNodeWithTag("tab/chats").performClick()
        compose.await("Passt. Glück auf!")
        save("7_chats_dunkel")
        container.settings.setAccent(Accent.BLUE)
        container.settings.setChatBackground(ChatBackground.DOTS)
        compose.onNodeWithText("kathrin").performClick()
        compose.await("Wird gemacht. Um drei an der Halde?")
        save("8_chat_dunkel_blau")
    }
}
