package de.kumpelfunk.app.ui

import de.kumpelfunk.app.images.PreparedImage
import de.kumpelfunk.app.R
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import android.view.ViewGroup
import android.view.View
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.SemanticsProperties
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.system.Os
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.video.VideoPreparer
import de.kumpelfunk.app.video.VideoSender
import de.kumpelfunk.app.video.writeTestVideo
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.BlobCipher
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Die Seite vor dem Senden eines Fotos und alles, was sich nur einmal ansehen lässt. */
@OptIn(ExperimentalTestApi::class)
class OnceScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(testContext())
    private val screen = TestScreen(compose)
    private val api = FakeServerApi()
    private val container = testContainer(api)
    private val store = container.store
    private val files = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    private val picture = File(files, "once-test.jpg")
    private val film = File(files, "once-test.mp4")

    @After
    fun after() { screen.close(); picture.delete(); film.delete() }

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(tag: String) = try {
        compose.waitUntil(WAIT) { exists(tag) }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("„$tag“ fehlt. Zu lesen ist: ${compose.texts()}", e)
    }
    private fun gone(tag: String) = compose.waitUntil(WAIT) { !exists(tag) }
    private fun described(text: String) = compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
    private fun awaitDescribed(text: String) = compose.waitUntil(15_000) { described(text) }
    private fun press(tag: String) { waitFor(tag); compose.waitUntil(WAIT) { runCatching { compose.onNodeWithTag(tag).press() }.isSuccess } }

    /** Der neue Stand kommt erst mit dem nächsten Bild an. */
    private fun switchIs(on: Boolean) = compose.waitUntil(WAIT) {
        compose.onNodeWithTag("onceSwitch").fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == ToggleableState(on)
    }

    private fun jpeg() = ByteArrayOutputStream().also {
        Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()

    /** Eine Galerie, die sofort ein Bild liefert. So geht nichts an echte Bilder des Handys. */
    private val gallery = object : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            check(contract is ActivityResultContracts.PickVisualMedia)
            picture.writeBytes(jpeg())
            Handler(Looper.getMainLooper()).post { dispatchResult(requestCode, Uri.fromFile(picture)) }
        }
    }

    private var fontScale = 1f
    private fun show() = compose.runOnUiThread {
        compose.activity.setContent {
            if (screen.visible) CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides gallery, LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        }
    }
    /** Wirklich neu aufbauen: Nur dann meldet Android ein Drehen. */
    private fun turn() { compose.activityRule.scenario.recreate(); show() }

    private fun openChat() {
        api.addUser("bob")
        if (store.contact("bob") == null) store.saveContact(Contact("bob"))
        container.settings.setStyle(AppStyle.SEAM)
        show()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        waitFor("messages")
    }

    private fun pick() {
        compose.onNodeWithContentDescription("Foto, Video und mehr senden").performClick()
        compose.await("Aus der Galerie")
        compose.onNodeWithText("Aus der Galerie").performClick()
        waitFor("photoPage")
    }

    private fun receive(plain: ByteArray = jpeg(), millis: Int = 0, expiresAfter: Int? = null, wrongKey: Boolean = false) {
        val (right, data) = BlobCipher.encrypt(plain)
        val key = if (wrongKey) ByteArray(32) else right
        val id = "b".repeat(43)
        api.blobs[id] = data
        val until = System.currentTimeMillis() + 86_400_000
        store.saveContact(Contact("bob"))
        store.saveMessage(StoredMessage(
            "1", "bob", false, Content.Once(id, key, MessageDigest.getInstance("SHA-256").digest(data), 1, 60, 80, millis, until = until, expiresAfter = expiresAfter),
            MessageState.RECEIVED, System.currentTimeMillis(), false, until,
        ))
    }

    private fun once() = store.messages("bob").single { it.id == "1" }.content as Content.Once
    private val ready = "Einmal ansehen, antippen"
    private fun openOnce() {
        compose.await(ready)
        compose.onNodeWithTag("once/1").performClick()
        waitFor("onceViewer")
    }
    private fun mine() = store.messages("bob").filter { it.outgoing }.map { it.content }

    @Test
    fun auswaehlenUndAbbrechenSendetNichts() {
        openChat()
        pick()
        compose.settle()
        assertEquals(0, mine().size)
        switchIs(false)
        compose.back()
        gone("photoPage")
        compose.settle()
        assertEquals(0, mine().size)
    }

    @Test
    fun mitSchalterEinmalUndBeimNaechstenFotoWiederAus() {
        openChat()
        pick()
        press("onceSwitch")
        switchIs(true)
        press("photoSend")
        gone("photoPage")
        compose.waitUntil(WAIT) { mine().singleOrNull() is Content.Once }
        pick()
        switchIs(false)
        press("photoSend")
        compose.waitUntil(WAIT) { mine().size == 2 }
        assertTrue(mine().last() is Content.Image)
        // Auch beim Absender gibt es davon keine Vorschau.
        compose.await("Einmal ansehen")
    }

    @Test
    fun drehenBehaeltFotoUndSchalter() {
        openChat()
        pick()
        press("onceSwitch")
        turn()
        waitFor("photoPage")
        switchIs(true)
        press("photoSend")
        compose.waitUntil(WAIT) { mine().singleOrNull() is Content.Once }
    }

    @Test
    fun antwortMitFotoBleibtEineAntwort() {
        store.saveContact(Contact("bob"))
        store.saveMessage(message("7", "Zeig mal", MessageState.RECEIVED))
        openChat()
        compose.await("Zeig mal")
        compose.onNodeWithText("Zeig mal").performTouchInput { longClick() }
        compose.await("Antworten")
        compose.onNodeWithText("Antworten").performClick()
        awaitDescribed("Antwort abbrechen")
        pick()
        compose.back()
        gone("photoPage")
        awaitDescribed("Antwort abbrechen")
        pick()
        press("photoSend")
        compose.waitUntil(WAIT) { mine().singleOrNull()?.replyTo == "7" }
        compose.waitUntil(WAIT) { !described("Antwort abbrechen") }
    }

    @Test
    fun schliessenLoeschtFuerImmer() {
        receive()
        openChat()
        openOnce()
        awaitDescribed("Foto groß")
        compose.await("Beim Schließen wird es gelöscht")
        assertTrue(once().gone && once().key.isEmpty())
        assertFalse(container.client.hasAttachment(store.messages("bob").single()))
        compose.onNodeWithContentDescription("Schließen").performClick()
        gone("onceViewer")
        compose.await("Angesehen und gelöscht")
        compose.onNodeWithTag("once/1", useUnmergedTree = true).performClick()
        compose.settle()
        assertFalse(exists("onceViewer"))
        assertEquals(1, api.downloads.get())
    }

    @Test
    fun verlassenSchliesstUndDrehenNicht() {
        receive()
        openChat()
        openOnce()
        turn()
        waitFor("onceViewer")
        awaitDescribed("Foto groß")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        gone("onceViewer")
        compose.await("Angesehen und gelöscht")
    }

    /** Wer die App genau beim Antippen verlässt, hat es nicht gesehen. */
    @Test
    fun ohneZuschauerBleibtEsUngeoeffnet() {
        receive()
        openChat()
        compose.await(ready)
        val viewer = OnceViewer()
        viewer.visible = false
        compose.runOnUiThread { viewer.open(container, store.messages("bob").single()) }
        compose.settle()
        assertEquals(null, viewer.shown.value)
        assertFalse(once().gone)
        viewer.visible = true
        compose.runOnUiThread { repeat(2) { viewer.open(container, store.messages("bob").single()) } }
        compose.waitUntil(WAIT) { viewer.shown.value != null }
        assertTrue(once().gone)
        compose.runOnUiThread { viewer.close() }
        assertEquals(null, viewer.shown.value)
    }

    @Test
    fun ohneNetzLaesstEsSichNeuVersuchen() {
        api.offline = true
        receive()
        openChat()
        compose.await("Nicht geladen. Noch einmal versuchen")
        api.offline = false
        compose.onNodeWithTag("once/1").performClick()
        compose.await(ready)
        // Einmal geladen, geht es auch ohne Netz auf.
        api.offline = true
        openOnce()
        awaitDescribed("Foto groß")
    }

    @Test
    fun fuerAlleGeloeschtSchliesstSich() {
        receive()
        openChat()
        openOnce()
        store.saveMessage(store.messages("bob").single().copy(content = Content.Deleted))
        gone("onceViewer")
        compose.await("Nachricht gelöscht")
    }

    @Test
    fun selbstloeschendesSchliesstSich() {
        receive(expiresAfter = 3_600)
        openChat()
        openOnce()
        store.deleteMessage(store.messages("bob").single())
        gone("onceViewer")
        gone("once/1")
    }

    @Test
    fun videoSpieltOhneSpeichern() {
        writeTestVideo(film)
        receive(film.readBytes(), millis = 3_000)
        openChat()
        // Ohne freies Netz wartet es auf den eigenen Tipp.
        compose.waitUntil(WAIT) { compose.count(ready) + compose.count("Antippen zum Laden") > 0 }
        if (compose.count(ready) == 0) compose.onNodeWithTag("once/1").performClick()
        openOnce()
        awaitDescribed("Anhalten")
        assertEquals(0, compose.count("Speichern"))
        compose.onNodeWithContentDescription("Anhalten").assertOnScreen()
        compose.onNodeWithContentDescription("Schließen").assertOnScreen()
    }

    @Test
    fun videoSeiteHatDenSchalterNurImChat() {
        writeTestVideo(film)
        val preparer = VideoPreparer(InstrumentationRegistry.getInstrumentation().targetContext)
        val sender = VideoSender()
        compose.runOnUiThread { sender.open(preparer, Uri.fromFile(film)) }
        var inChat by mutableStateOf(true)
        screen.show { KumpelfunkTheme { VideoDraft(sender, preparer, mayOnce = inChat) { } } }
        compose.await("0:00 bis 0:03 (Länge 0:03)")
        switchIs(false)
        press("onceSwitch")
        switchIs(true)
        assertTrue(sender.draft.value!!.once)
        compose.runOnUiThread { inChat = false }
        gone("onceSwitch")
        compose.runOnUiThread { inChat = true; sender.open(preparer, Uri.fromFile(film)) }
        compose.await("0:00 bis 0:03 (Länge 0:03)")
        switchIs(false)
        compose.runOnUiThread { sender.close() }
    }

    @Test
    fun listeUndZitatNennenEsBeimNamen() {
        receive()
        store.saveMessage(StoredMessage("2", "carl", false, Content.Once("c", ByteArray(0), ByteArray(0), 1, 1, 1, 2_000), MessageState.RECEIVED, 5, false))
        store.saveContact(Contact("carl"))
        container.settings.setStyle(AppStyle.SEAM)
        show()
        compose.await("Foto, einmal ansehen")
        compose.await("Video, einmal ansehen")
        store.saveMessage(StoredMessage("3", "bob", true, Content.Text("Schön", replyTo = "1"), MessageState.SENT, System.currentTimeMillis() + 1, true))
        compose.onNodeWithText("bob").performClick()
        compose.await("Foto, einmal ansehen")
    }

    @Test
    fun doppelteSchrift() {
        fontScale = 2f
        receive()
        openChat()
        pick()
        for (style in AppStyle.entries) {
            container.settings.setStyle(style)
            waitFor("photoSend")
            compose.onNodeWithTag("photoSend").assertOnScreen()
            compose.scrollTo(compose.onNodeWithTag("onceSwitch"))
        }
        compose.back()
        openOnce()
        compose.onNodeWithContentDescription("Schließen").assertOnScreen()
    }

    // --- Beschädigt ---

    /** Man erfährt es beim Antippen, und es gilt weiter als ungeöffnet. */
    private fun brokenStaysUnopened() {
        // Auch beim zweiten Antippen.
        repeat(2) {
            openOnce()
            compose.await("Die Datei ist beschädigt und lässt sich nicht öffnen.")
            assertEquals(0, compose.count("Beim Schließen wird es gelöscht"))
            compose.onNodeWithContentDescription("Schließen").performClick()
            gone("onceViewer")
        }
        compose.await(ready)
        assertFalse(once().gone || once().key.isEmpty())
        assertTrue(container.client.hasAttachment(store.messages("bob").single()))
    }

    @Test
    fun beschaedigteDateiSagtEsBeimAntippen() {
        receive()
        openChat()
        compose.await(ready)
        val stored = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "$testName/images").listFiles().orEmpty()
        assertEquals(1, stored.size)
        stored.single().writeBytes(ByteArray(100))
        brokenStaysUnopened()
    }

    @Test
    fun falscherSchluesselSagtEsBeimAntippen() {
        receive(wrongKey = true)
        openChat()
        brokenStaysUnopened()
    }

    // --- Im falschen Augenblick ---

    /** Weg und gleich wieder da, während es noch aufgeht: Gesehen hat es niemand, also bleibt es zu. */
    @Test
    fun abgebrochenesOeffnenVerbrauchtNichts() {
        receive()
        openChat()
        compose.await(ready)
        val viewer = OnceViewer()
        val message = store.messages("bob").single()
        // Solange hier geschrieben wird, kommt das Öffnen nicht voran.
        store.transaction {
            compose.runOnUiThread { viewer.open(container, message) }
            Thread.sleep(300)
            compose.runOnUiThread { viewer.close() }
        }
        compose.settle()
        assertFalse(once().gone)
        assertEquals(null, viewer.shown.value)
    }

    /** Gleich nach dem Drehen gibt es noch keine Seite, die es schließen könnte. */
    @Test
    fun verlassenDirektNachDemDrehenSchliesst() {
        receive()
        openChat()
        openOnce()
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        show()
        compose.await("Angesehen und gelöscht")
        compose.settle()
        assertFalse(exists("onceViewer"))
    }

    @Test
    fun telefonanrufSchliesst() {
        receive()
        openChat()
        openOnce()
        awaitDescribed("Foto groß")
        compose.settle()
        val audio = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(AudioManager::class.java)
        try {
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            gone("onceViewer")
        } finally {
            audio.mode = AudioManager.MODE_NORMAL
        }
    }

    /** Das erste Foto lädt langsam und scheitert erst, als schon das zweite zu sehen ist. */
    @Test
    fun abgebrochenesFotoStoertDasNaechsteNicht() {
        val slow = File(files, "once-slow").apply { delete() }
        Os.mkfifo(slow.path, 384)
        picture.writeBytes(jpeg())
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val sender = PhotoSender()
        try {
            compose.runOnUiThread { sender.open(resolver, Uri.fromFile(slow)) }
            Thread.sleep(300)
            compose.runOnUiThread { sender.close(); sender.open(resolver, Uri.fromFile(picture)) }
            compose.waitUntil(WAIT) { sender.draft.value?.image != null }
            slow.outputStream().use { it.write(1) }
            compose.settle()
            assertTrue(sender.draft.value?.image != null)
            assertEquals(null, sender.failed.value)
        } finally {
            slow.delete()
        }
    }

    /** Kleiner Bildschirm und doppelte Schrift. */
    @Test
    fun videoSeitePasstAufKleineHandys() {
        writeTestVideo(film)
        val preparer = VideoPreparer(InstrumentationRegistry.getInstrumentation().targetContext)
        val sender = VideoSender()
        compose.runOnUiThread { sender.open(preparer, Uri.fromFile(film)) }
        screen.show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density * 1.7f, 2f)) {
                KumpelfunkTheme { VideoDraft(sender, preparer, mayOnce = true) { } }
            }
        }
        waitFor("onceSwitch")
        press("onceSwitch")
        compose.settle()
        compose.onNodeWithText("Senden").assertOnScreen()
        compose.onNodeWithText("Abbrechen").assertOnScreen()
        compose.scrollTo(compose.onNodeWithTag("onceSwitch"))
        compose.runOnUiThread { sender.close() }
    }

    private fun awake(view: View): Boolean = view.keepScreenOn || view is ViewGroup && (0 until view.childCount).any { awake(view.getChildAt(it)) }

    /** Ginge der Bildschirm mittendrin von selbst aus, wäre der Rest für immer weg. */
    @Test
    fun beimVideoBleibtDerBildschirmAn() {
        writeTestVideo(film)
        val content = Content.Once("b", ByteArray(0), ByteArray(0), 1, 320, 240, 3_000, gone = true)
        val shown = OnceViewer.Shown(StoredMessage("1", "bob", false, content, MessageState.RECEIVED, 1, true), content, null, film.readBytes())
        screen.show { KumpelfunkTheme { OnceView(shown) { } } }
        val window = compose.activity.window.decorView
        compose.waitUntil(WAIT) { awake(window) }
        // Ist es zu Ende, darf er wieder ausgehen. Sonst bliebe ein vergessenes Handy offen liegen.
        compose.waitUntil(20_000) { !awake(window) }
    }

    /** Ganz zu sehen, nicht abgeschnitten. */
    private fun whole(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().let { it.boundsInRoot.height >= it.size.height - 1 }

    @Test
    fun aufKleinenHandysStehtDerSchalterOhneRollenDa() {
        val photo = PreparedImage(jpeg(), 60, 80)
        var draft by mutableStateOf(PhotoSender.Draft(photo, Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)))
        screen.show { KumpelfunkTheme { Box(Modifier.size(360.dp, 580.dp)) { PhotoPage(draft, {}, {}) {} } } }
        waitFor("onceSwitch")
        assertTrue(whole(compose.onNodeWithTag("onceSwitch")))
        compose.runOnUiThread { draft = draft.copy(error = R.string.image_broken) }
        compose.await("Bild kann nicht angezeigt werden.")
        assertTrue(whole(compose.onNodeWithText("Bild kann nicht angezeigt werden.")))
    }

    @Test
    fun videoSeiteZeigtFehlerAuchAufKleinenHandys() {
        writeTestVideo(film)
        val preparer = VideoPreparer(InstrumentationRegistry.getInstrumentation().targetContext)
        val sender = VideoSender()
        compose.runOnUiThread { sender.open(preparer, Uri.fromFile(film)) }
        screen.show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density * 1.7f, 2f)) {
                KumpelfunkTheme { VideoDraft(sender, preparer, mayOnce = true) { } }
            }
        }
        waitFor("onceSwitch")
        compose.runOnUiThread { sender.draft.value = sender.draft.value!!.copy(once = true, error = R.string.image_broken) }
        compose.await("Bild kann nicht angezeigt werden.")
        assertTrue(whole(compose.onNodeWithText("Bild kann nicht angezeigt werden.")))
        compose.onNodeWithText("Senden").assertOnScreen()
        compose.runOnUiThread { sender.close() }
    }
}
