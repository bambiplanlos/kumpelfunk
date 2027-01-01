package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.Net
import de.kumpelfunk.app.video.VideoPreparer
import de.kumpelfunk.app.video.writeTestVideo
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.MomentAction
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.crypto.BlobCipher
import de.kumpelfunk.core.moments.MomentState
import de.kumpelfunk.core.moments.Moments
import de.kumpelfunk.core.moments.StoredMoment
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.wire.ClientFrame
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class ClipScreensTest {
    @get:Rule
    val compose = createComposeRule(testContext())
    private val screen = TestScreen(compose)
    private val api = FakeServerApi().apply { knowsMoments = true; knowsClips = true }
    private val container = testContainer(api)
    private val store = container.store
    private val net = MutableStateFlow(Net.FREE)
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val film = File(VideoPreparer.folder(context), "clip-test.mp4")

    @After
    fun closeScreen() {
        screen.close()
        film.delete()
    }

    private fun tags(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size
    private fun awaitTag(tag: String) = compose.waitUntil(WAIT) { tags(tag) == 1 }
    private fun gone(tag: String) = compose.waitUntil(WAIT) { tags(tag) == 0 }
    private fun tap(tag: String) { awaitTag(tag); compose.onNodeWithTag(tag).press() }
    private fun says(text: String) = compose.onAllNodes(hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()
    private fun playing(name: String, text: String) = compose.waitUntil(WAIT) {
        compose.onAllNodes(hasTestTag("clip") and hasContentDescription("Clip von $name: $text")).fetchSemanticsNodes().size == 1
    }

    private fun show(style: AppStyle = AppStyle.AURORA) {
        container.settings.setStyle(style)
        screen.show { CompositionLocalProvider(LocalNet provides { net }) { KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) } } }
    }

    private fun people(vararg names: String) = names.forEach { api.addUser(it); store.saveContact(Contact(it)) }

    private fun jpeg() = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()

    /** Ein Clip, wie er ankommt: Die Datei liegt noch auf dem Server. [ago] in Minuten. */
    private fun receive(owner: String, text: String, ago: Int = 0, mp4: ByteArray = mp4()) {
        val id = "c-$text"
        val (key, data) = BlobCipher.encrypt(mp4)
        val blob = id.filter { it.isLetterOrDigit() }.padEnd(43, 'x')
        api.blobs[blob] = data
        val now = System.currentTimeMillis() - ago * 60_000L
        store.saveMoment(StoredMoment(
            owner, id, Content.Moment(id, MomentAction.SHARE, MomentKind.CLIP, blob, key, MessageDigest.getInstance("SHA-256").digest(data), mp4.size, 320, 240, 2_000, jpeg(), text),
            now, now + Moments.CLIP_LIFETIME, false, MomentState.RECEIVED,
        ))
    }

    private fun mp4(): ByteArray {
        if (film.length() == 0L) writeTestVideo(film, seconds = 2)
        return film.readBytes()
    }

    private fun own(id: String, text: String = "", state: MomentState = MomentState.SHARED, ago: Int = 0) {
        val now = System.currentTimeMillis() - ago * 60_000L
        store.saveMoment(StoredMoment(
            "anna", id, Content.Moment(id, MomentAction.SHARE, MomentKind.CLIP, "c".repeat(43), ByteArray(0), ByteArray(0), 1, 40, 60, 2_000, jpeg(), text),
            now, now + Moments.CLIP_LIFETIME, true, state, listOf("bob"),
        ))
    }

    @Test
    fun ohneKontakteOderMitAltemServerGibtEsKeinTeilen() {
        api.knowsClips = false
        people("bob")
        show()
        awaitTag("orbit/bob")
        compose.settle()
        assertEquals(0, tags("shareClip"))
        assertEquals(0, compose.count("Clips"))
    }

    @Test
    fun versteckteBlockierteUndAusgeblendeteTauchenNirgendsAuf() {
        people("bob", "eva", "uwe", "ida")
        for (name in listOf("bob", "eva", "uwe", "ida")) receive(name, name)
        store.saveContact(store.contact("eva")!!.copy(hidden = true))
        store.saveContact(store.contact("uwe")!!.copy(blocked = true))
        container.client.moments.mute("ida", true)
        show()
        awaitTag("clip/c-bob")
        for (name in listOf("eva", "uwe", "ida")) assertEquals(0, tags("clip/c-$name"), name)
        tap("clip/c-bob")
        playing("bob", "bob")
        compose.onNodeWithTag("clips").performTouchInput { swipeUp() }
        awaitTag("clipsEnd")
        compose.await("Alles gesehen")
    }

    @Test
    fun ansehenWischenUndNochMalVonVorn() {
        people("bob", "carla")
        receive("bob", "alt", ago = 10)
        receive("carla", "neu")
        show()
        tap("clip/c-neu")
        playing("carla", "neu")
        compose.waitUntil(WAIT) { store.moment("carla", "c-neu")!!.seen }
        assertFalse(store.moment("bob", "c-alt")!!.seen, "nur vorausgeladen")
        // Im WLAN liegt der nächste schon bereit.
        compose.waitUntil(WAIT) { container.client.moments.isLoaded("bob", "c-alt") }
        compose.onNodeWithTag("clips").performTouchInput { swipeUp() }
        playing("bob", "alt")
        compose.waitUntil(WAIT) { store.moment("bob", "c-alt")!!.seen }
        compose.onNodeWithTag("clips").performTouchInput { swipeUp() }
        compose.await("Noch mal von vorn")
        compose.onNodeWithText("Noch mal von vorn").press()
        playing("carla", "neu")
        assertEquals(2, api.downloads.get(), "nichts zweimal geladen")
        assertTrue(api.sent.filterIsInstance<ClientFrame.Send>().none { it.to == "carla" }, "niemand erfährt vom Ansehen")
    }

    /** Gleich nach dem Öffnen weiter, während der erste noch lädt: Nur der gezeigte läuft, und das Vorladen beginnt nicht von vorn. */
    @Test
    fun schnellesWischenLaedtJedenNurEinmal() {
        people("bob")
        receive("bob", "c", ago = 10)
        receive("bob", "b", ago = 5)
        receive("bob", "a")
        api.onDownload = { kotlinx.coroutines.delay(1_500) }
        show()
        tap("clip/c-a")
        playing("bob", "a")
        compose.waitUntil(WAIT) { api.downloads.get() == 2 }
        for (name in listOf("b", "c")) {
            compose.onNodeWithTag("clips").performTouchInput { swipeUp() }
            playing("bob", name)
        }
        compose.waitUntil(WAIT) { store.moment("bob", "c-c")!!.seen }
        compose.settle()
        assertEquals(3, api.downloads.get(), "jeder nur einmal")
        assertEquals(1, tags("videoPicture"), "nur ein Spieler")
    }

    @Test
    fun mobilLaedtNichtsOhneTippen() {
        net.value = Net.COSTS
        people("bob")
        receive("bob", "x")
        show()
        tap("clip/c-x")
        awaitTag("clipTap")
        compose.settle()
        assertEquals(0, api.downloads.get())
        assertFalse(store.moment("bob", "c-x")!!.seen)
        compose.onNodeWithTag("clip").press()
        compose.waitUntil(WAIT) { store.moment("bob", "c-x")!!.seen }
        assertEquals(1, api.downloads.get())
    }

    @Test
    fun schalterErlaubtMobilAberLaedtNichtVoraus() {
        net.value = Net.COSTS
        container.settings.setMobileClips(true)
        people("bob")
        receive("bob", "alt", ago = 5)
        receive("bob", "neu")
        show()
        tap("clip/c-neu")
        compose.waitUntil(WAIT) { store.moment("bob", "c-neu")!!.seen }
        compose.settle()
        assertEquals(1, api.downloads.get())
    }

    @Test
    fun ohneNetzStehtDasDa() {
        net.value = Net.NONE
        people("bob")
        receive("bob", "x")
        show()
        tap("clip/c-x")
        awaitTag("clipTap")
        compose.await("Gerade kein Internet")
    }

    @Test
    fun fehlerBeschaedigtUndWegWerdenGenannt() {
        people("bob")
        receive("bob", "kaputt", mp4 = ByteArray(500))
        receive("bob", "weg", ago = 5)
        api.blobs.keys.removeAll { it.startsWith("cweg") }
        show()
        tap("clip/c-kaputt")
        compose.await("Dieser Clip kann nicht abgespielt werden.")
        compose.onNodeWithTag("clips").performTouchInput { swipeUp() }
        compose.await("Dieser Clip ist nicht mehr verfügbar.")
    }

    @Test
    fun antwortLandetImRichtigenChat() {
        people("bob", "carla")
        receive("carla", "alt", ago = 5)
        receive("bob", "neu")
        show()
        tap("clip/c-neu")
        playing("bob", "neu")
        compose.onNodeWithTag("clips").performTouchInput { swipeUp() }
        playing("carla", "alt")
        press("Antworten")
        awaitTag("clipAnswerText")
        compose.onNodeWithTag("clipAnswerText").performTextInput("Stark!")
        compose.onNodeWithContentDescription("Senden").press()
        compose.waitUntil(WAIT) { (store.messages("carla").singleOrNull()?.content as? Content.Text)?.let { it.text == "Stark!" && it.toClip } == true }
        assertTrue(store.messages("bob").isEmpty())
        gone("clipAnswerText")
        press("Smiley")
        compose.waitUntil(WAIT) { tags("clipSmiley") == Content.REACTIONS.size }
        compose.onAllNodesWithTag("clipSmiley")[0].press()
        compose.waitUntil(WAIT) { store.messages("carla").size == 2 }
    }

    /** In der echten App gilt der Schutz am Hauptfenster. Jedes Fenster darüber muss ihn übernehmen. */
    @Test
    fun auchDasAntwortfensterIstVorBildschirmfotosGeschuetzt() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 29)
        people("bob")
        receive("bob", "x")
        container.settings.setStyle(AppStyle.AURORA)
        screen.show {
            androidx.activity.compose.LocalActivity.current!!.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            CompositionLocalProvider(LocalNet provides { net }) { KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) } }
        }
        tap("clip/c-x")
        playing("bob", "x")
        press("Antworten")
        awaitTag("clipAnswer")
        val open = compose.runOnUiThread {
            android.view.inspector.WindowInspector.getGlobalWindowViews().filter { it.isAttachedToWindow }
                .map { (it.layoutParams as android.view.WindowManager.LayoutParams).flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0 }
        }
        assertTrue(open.size >= 3 && open.all { it }, "$open")
    }

    /** Nebenan steht derselbe Knopf schon bereit, gemeint ist der auf dem Bildschirm. */
    private fun press(label: String) {
        val node = compose.onAllNodes(hasContentDescription(label))
        val index = node.fetchSemanticsNodes().indexOfFirst { it.boundsInRoot.height > 0 && it.placed() }
        node[index].press()
    }

    @Test
    fun blockierenNimmtSeineClipsSofortWeg() {
        people("bob", "carla")
        receive("carla", "alt", ago = 5)
        receive("bob", "neu")
        show()
        tap("clip/c-neu")
        playing("bob", "neu")
        press("Mehr")
        compose.await("Clip melden")
        assertEquals(1, compose.count("Momente und Clips ausblenden"))
        compose.onNodeWithText("Kontakt blockieren").press()
        compose.waitUntil(WAIT) { compose.texts().any { "Auch seine Clips verschwinden bei dir." in it } }
        tap("confirm")
        playing("carla", "alt")
        assertTrue(store.moments().none { it.owner == "bob" })
    }

    @Test
    fun tonBleibtBeimWeiterwischenAus() {
        people("bob")
        receive("bob", "alt", ago = 5)
        receive("bob", "neu")
        show()
        tap("clip/c-neu")
        playing("bob", "neu")
        press("Ton ausschalten")
        compose.waitUntil(WAIT) { says("Ton einschalten") }
        compose.onNodeWithTag("clips").performTouchInput { swipeUp() }
        playing("bob", "alt")
        assertTrue(says("Ton einschalten") && !says("Ton ausschalten"))
    }

    @Test
    fun andereStileHabenEineZeileInDerChatliste() {
        people("bob")
        receive("bob", "neu")
        own("o1")
        show(AppStyle.SEAM)
        compose.await("Clips · 1 neu")
        awaitTag("shareClip")
        tap("openClips")
        playing("bob", "neu")
        compose.onNodeWithContentDescription("Zurück").press()
        tap("ownClips")
        awaitTag("myClip/o1")
    }

    @Test
    fun meineClipsNennenRestzeitUndGrundUndFragenVorDemLoeschen() {
        people("bob")
        own("o1", "Zelten")
        own("o2", "Zu voll", MomentState.NO_ROOM, ago = 3 * 24 * 60)
        api.blobs["c".repeat(43)] = ByteArray(1)
        show()
        tap("ownClips")
        compose.await("noch 7 Tage")
        compose.await("noch 4 Tage")
        compose.await("Auf dem Server ist kein Platz für diesen Clip. Lösch ihn und versuch es später noch einmal.")
        tap("deleteClip/o1")
        compose.await("Clip löschen?")
        assertEquals(2, store.moments().size)
        tap("confirm")
        compose.waitUntil(WAIT) { store.moments().map { it.id } == listOf("o2") && tags("myClip/o1") == 0 }
        awaitTag("newClip")
        compose.back()
        awaitTag("home")
    }

    @Test
    fun amViertenTagesclipStehtDerGrundSchonAmAnfang() {
        people("bob")
        repeat(3) { own("o$it") }
        show()
        tap("shareClip")
        compose.await("Du hast in den letzten 24 Stunden schon 3 Clips geteilt. Lösch einen davon oder warte etwas.")
        compose.onNodeWithTag("momentSources").assertIsNotEnabled()
        assertEquals(0, compose.count("Foto aufnehmen"))
    }

    /** Galerie, die sofort das Testvideo liefert. So geht nichts an echte Bilder des Handys. */
    private inner class Gallery : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            check(contract is ActivityResultContracts.PickVisualMedia)
            val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".files", film)
            Handler(Looper.getMainLooper()).post { dispatchResult(requestCode, uri) }
        }
    }

    private fun sharing(seconds: Int) {
        people("bob", "carla")
        writeTestVideo(film, seconds = seconds)
        container.settings.setStyle(AppStyle.NEON)
        screen.show {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides Gallery(), LocalNet provides { net }) {
                KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) }
            }
        }
        tap("shareClip")
        compose.await("Video auswählen")
        compose.onNodeWithText("Video auswählen").press()
        awaitTag("clipSubmit")
    }

    @Test
    fun teilenMitTextAnEinenKommtInMeineClips() {
        sharing(seconds = 2)
        compose.onNodeWithTag("clipText").performTextInput("Runde um den See")
        tap("clipAudience")
        tap("audience/people")
        awaitTag("person/bob")
        compose.onNodeWithTag("clipSubmit").assertIsNotEnabled()
        compose.onNodeWithTag("person/bob").press()
        compose.await("Teilen (1)")
        tap("clipSubmit")
        compose.waitUntil(30_000) { store.moments().size == 1 }
        val clip = store.moments().single()
        assertEquals(listOf("Runde um den See", MomentKind.CLIP, listOf("bob")), listOf(clip.content.text, clip.content.kind, clip.recipients))
        awaitTag("myClip/${clip.id}")
        compose.waitUntil(WAIT) { api.sent.filterIsInstance<ClientFrame.Send>().any { it.clip && it.to == "bob" } }
        assertTrue(api.sent.filterIsInstance<ClientFrame.Send>().none { it.clip && it.to != "bob" })
    }

    @Test
    fun vierzigSekundenGehenNurGekuerzt() {
        sharing(seconds = 40)
        compose.await("Höchstens 30 Sekunden. Schieb die Punkte auf den Teil, den du teilen willst.")
        tap("clipSubmit")
        compose.waitUntil(120_000) { store.moments().size == 1 }
        assertTrue(store.moments().single().content.durationMillis in 1..31_000)
    }

    @Test
    fun zurueckVerwirftDenAngefangenen() {
        sharing(seconds = 2)
        compose.back()
        awaitTag("shareClip")
        tap("shareClip")
        compose.await("Video auswählen")
        assertEquals(0, tags("clipSubmit"))
        assertTrue(store.moments().isEmpty())
    }

    @Test
    fun aufNiedrigemBildschirmMitGrosserSchriftBleibtAllesErreichbar() {
        people("bob")
        receive("bob", "neu")
        container.settings.setStyle(AppStyle.AURORA)
        screen.show { CompositionLocalProvider(LocalNet provides { net }) { KumpelfunkTheme(container.settings) { LowScreen { KumpelfunkRoot(container) } } } }
        awaitTag("clip/c-neu")
        compose.onNodeWithTag("clip/c-neu").press()
        playing("bob", "neu")
        for (label in listOf("Smiley", "Antworten", "Ton ausschalten", "Mehr")) compose.onNodeWithContentDescription(label).assertOnScreen()
    }
}
