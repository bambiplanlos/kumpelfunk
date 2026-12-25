package de.kumpelfunk.app.ui

import kotlinx.coroutines.runBlocking
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.BlobCipher
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class ImageMessageTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)

    @After
    fun closeScreen() = screen.close()

    private val api = FakeServerApi()
    private val container = testContainer(api)

    private fun receive(plain: ByteArray?, width: Int = 40, height: Int = 30) {
        val (key, data) = BlobCipher.encrypt(plain ?: ByteArray(1))
        val id = "b".repeat(43)
        if (plain != null) api.blobs[id] = data
        val sha = MessageDigest.getInstance("SHA-256").digest(data)
        container.store.saveContact(Contact("bob"))
        container.store.saveMessage(
            StoredMessage("1", "bob", false, Content.Image(id, key, sha, 1, width, height), MessageState.RECEIVED, 1, false),
        )
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
    }

    private fun jpeg() = ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(40, 30, android.graphics.Bitmap.Config.ARGB_8888)
            .compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()

    private fun awaitDescribed(text: String) =
        compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun bildWirdGezeigtUndLaesstSichOeffnen() {
        receive(jpeg())
        awaitDescribed("Foto")
        compose.onNodeWithContentDescription("Foto").performTouchInput { longClick() }
        awaitDescribed("Mit 👍 reagieren")
        compose.onNodeWithText("Antworten").performClick()
        awaitDescribed("Antwort abbrechen")
        compose.onNodeWithContentDescription("Foto").performClick()
        awaitDescribed("Foto groß")
        compose.onNodeWithContentDescription("Schließen").performClick()
        compose.onNodeWithContentDescription("Foto").assertIsDisplayed()
    }

    /** Kommt die Datei erst an, wenn die Nachricht schon gelöscht ist, darf nichts davon liegen bleiben. */
    @Test
    fun geloeschtBeimLadenHinterlaesstKeineDatei() {
        val (key, data) = BlobCipher.encrypt(jpeg())
        val id = "b".repeat(43)
        api.blobs[id] = data
        val sha = MessageDigest.getInstance("SHA-256").digest(data)
        val gone = StoredMessage("1", "bob", false, Content.Image(id, key, sha, 1, 40, 30), MessageState.RECEIVED, 1, false)
        assertTrue(runCatching { runBlocking { container.client.loadAttachment(gone) } }.isFailure)
        assertFalse(container.client.hasAttachment(gone))
        assertTrue(api.blobs.isEmpty())
    }

    /** Selbstlöschende Bilder verschwinden auch, während sie groß zu sehen sind. */
    @Test
    fun geloeschtesBildSchliesstSich() {
        receive(jpeg())
        awaitDescribed("Foto")
        compose.onNodeWithContentDescription("Foto").performClick()
        awaitDescribed("Foto groß")
        container.store.deleteMessage(container.store.messages("bob").single())
        for (text in listOf("Foto groß", "Foto"))
            compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun unsinnStattBildZeigtHinweis() {
        receive("kein Bild".toByteArray(), width = 0, height = -5)
        compose.await("Bild kann nicht angezeigt werden.")
    }

    @Test
    fun abgelaufenesBildZeigtHinweis() {
        receive(null)
        compose.await("Dieses Bild ist nicht mehr verfügbar.")
    }

    @Test
    fun ohneNetzLaesstSichNeuVersuchen() {
        api.offline = true
        receive(jpeg())
        compose.await("Bild nicht geladen. Zum Wiederholen antippen.")
        api.offline = false
        compose.onNodeWithText("Bild nicht geladen. Zum Wiederholen antippen.").performClick()
        awaitDescribed("Foto")
    }
}
