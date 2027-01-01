package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.system.Os
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.video.RecordVideo
import de.kumpelfunk.app.video.TakePhoto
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
import de.kumpelfunk.core.wire.ServerFrame
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class MomentScreensTest {
    @get:Rule
    val compose = createComposeRule(testContext())
    private val screen = TestScreen(compose)

    @After
    fun closeScreen() = screen.close()

    private val api = FakeServerApi().apply { knowsMoments = true }
    private val container = testContainer(api)

    private fun show() = screen.show { KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) } }
    private fun tags(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size
    private fun awaitTag(tag: String) = compose.waitUntil(WAIT) { tags(tag) == 1 }

    /** Ein Foto, wie es ankommt: Die Datei liegt noch auf dem Server. */
    private fun receive(owner: String, id: String, text: String = "") {
        val jpeg = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        val (key, data) = BlobCipher.encrypt(jpeg)
        val blob = id.padEnd(43, 'x')
        api.blobs[blob] = data
        val hash = MessageDigest.getInstance("SHA-256").digest(data)
        val now = System.currentTimeMillis()
        container.store.saveMoment(StoredMoment(
            owner, id, Content.Moment(id, MomentAction.SHARE, MomentKind.PHOTO, blob, key, hash, jpeg.size, 40, 60, 0, jpeg, text),
            now, now + Moments.LIFETIME, false, MomentState.RECEIVED,
        ))
    }

    @Test
    fun ohneKontakteOderMitAltemServerGibtEsKeinTeilen() {
        api.knowsMoments = false
        container.store.saveContact(Contact("bob"))
        show()
        compose.await("bob")
        compose.settle()
        assertEquals(0, tags("shareMoment"))
    }

    @Test
    fun neuerMomentWirdGezeigtUndGiltDanachAlsAngesehen() {
        container.store.saveContact(Contact("bob"))
        receive("bob", "m1", "Schöne Grüße")
        show()
        awaitTag("moments/bob")
        compose.onNodeWithContentDescription("bob, neuer Moment").press()
        compose.await("Schöne Grüße")
        compose.waitUntil(WAIT) { container.store.moment("bob", "m1")!!.seen }
    }

    /** Beim Ansehen gelöscht: Das Bild darf nicht stehen bleiben. */
    @Test
    fun geloeschterMomentVerschwindetBeimAnsehen() {
        container.store.saveContact(Contact("bob"))
        receive("bob", "m1", "Schöne Grüße")
        show()
        awaitTag("moments/bob")
        compose.onNodeWithTag("moments/bob").press()
        compose.await("Schöne Grüße")
        container.store.deleteMoment("bob", "m1")
        compose.waitUntil(WAIT) { compose.count("Schöne Grüße") == 0 && tags("moment") == 0 }
    }

    /** Sonst gälte der nächste als angesehen, obwohl ihn niemand geöffnet hat, und der Absender erführe das womöglich. */
    @Test
    fun geloeschterMomentOeffnetKeinenAnderen() {
        container.store.saveContact(Contact("bob"))
        receive("bob", "m1", "Schöne Grüße")
        receive("bob", "m2", "Noch einer")
        show()
        awaitTag("moments/bob")
        compose.onNodeWithTag("moments/bob").press()
        compose.await("Schöne Grüße")
        container.store.deleteMoment("bob", "m1")
        compose.waitUntil(WAIT) { compose.count("Schöne Grüße") == 0 }
        compose.settle()
        assertEquals(0, tags("moment"))
        assertTrue(!container.store.moment("bob", "m2")!!.seen)
    }

    @Test
    fun versteckterBlockierterUndAusgeblendeterKontaktStehtNichtInDerReihe() {
        container.store.saveContact(Contact("bob"))
        container.store.saveContact(Contact("eva", hidden = true))
        container.store.saveContact(Contact("uwe", blocked = true))
        container.store.saveContact(Contact("ida"))
        for (name in listOf("bob", "eva", "uwe", "ida")) receive(name, "m-$name")
        container.client.moments.mute("ida", true)
        show()
        awaitTag("moments/bob")
        for (name in listOf("eva", "uwe", "ida")) assertEquals(0, tags("moments/$name"), name)
        container.client.moments.mute("ida", false)
        awaitTag("moments/ida")
    }

    @Test
    fun gesehenAnzeigenIstAnfangsAus() {
        container.store.saveContact(Contact("bob"))
        screen.show { KumpelfunkTheme(container.settings) { SettingsPageScreen(container, SettingsPage.PRIVACY, true, {}, {}, {}, {}) } }
        awaitTag("momentReceipts")
        compose.onNodeWithTag("momentReceipts").assertIsOff()
        compose.waitUntil(WAIT) { runCatching { compose.onNodeWithTag("momentReceipts").press() }.isSuccess }
        compose.waitUntil(WAIT) { container.store.momentReceipts() }
        compose.waitUntil(WAIT) { runCatching { compose.onNodeWithTag("momentReceipts").assertIsOn() }.isSuccess }
    }

    @Test
    fun teilenZeigtErklaerungUndDieWahl() {
        container.store.saveContact(Contact("bob"))
        show()
        awaitTag("shareMoment")
        compose.onNodeWithTag("shareMoment").press()
        compose.await("Foto aufnehmen")
        assertTrue(compose.count("Video aufnehmen") == 1)
        compose.onNodeWithText("Foto oder Video auswählen").fetchSemanticsNode()
    }

    /** Galerie und Kamera, die sofort etwas liefern. So geht nichts an echte Bilder des Handys. */
    private inner class Phone(private val picked: ((File) -> Uri)? = null) : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        private val context = InstrumentationRegistry.getInstrumentation().targetContext
        private val file = File(context.cacheDir, "moment-test")

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            val result: Any = when (contract) {
                is ActivityResultContracts.RequestPermission -> true
                is ActivityResultContracts.PickVisualMedia -> picked?.invoke(file) ?: Uri.fromFile(file.also { it.writeBytes(jpeg()) })
                is TakePhoto -> true.also { write(input as Uri, jpeg()) }
                is RecordVideo -> {
                    writeTestVideo(file, seconds = 2)
                    true.also { write(input as Uri, file.readBytes()) }
                }
                else -> error("unexpected contract")
            }
            Handler(Looper.getMainLooper()).post { dispatchResult(requestCode, result) }
        }

        private fun write(uri: Uri, data: ByteArray) = context.contentResolver.openOutputStream(uri)!!.use { it.write(data) }
        private fun jpeg() = ByteArrayOutputStream().also {
            Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it)
        }.toByteArray()
        fun delete() = file.delete()
    }

    private fun openSharing(phone: Phone) {
        screen.show {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides phone) {
                KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) }
            }
        }
        awaitTag("shareMoment")
        compose.onNodeWithTag("shareMoment").press()
    }

    private fun moments() = api.sent.filterIsInstance<ClientFrame.Send>().filter { it.moment }

    /** Von der Quelle bis zur Bestätigung des Servers, dass er unterwegs ist. */
    private fun share(source: String, kind: MomentKind, phone: Phone = Phone(), prepare: () -> Unit = {}, choose: () -> Unit = {}) {
        for (name in listOf("bob", "carla")) {
            api.addUser(name)
            container.store.saveContact(Contact(name))
        }
        try {
            openSharing(phone)
            compose.await(source)
            compose.onNodeWithText(source).press()
            prepare()
            awaitTag("momentSubmit")
            compose.onNodeWithTag("momentText").performTextInput("Hallo")
            choose()
            compose.onNodeWithTag("momentSubmit").press()
            compose.waitUntil(WAIT) { container.store.moments().any { it.content.kind == kind } }
            val to = container.store.moments().single().recipients.toSet()
            compose.waitUntil(WAIT) { moments().map { it.to }.toSet() == to }
            moments().forEach { api.frames.trySend(ServerFrame.Accepted(it.id)) }
            compose.waitUntil(WAIT) { container.store.moments().single().state == MomentState.SHARED }
            assertEquals("Hallo", container.store.moments().single().content.text)
            awaitTag("ownMoments")
        } finally {
            phone.delete()
        }
    }

    private fun cutVideo() {
        compose.waitUntil(WAIT) { runCatching { compose.onNodeWithText("Weiter").press() }.isSuccess }
        compose.waitUntil(30_000) { tags("momentSubmit") == 1 }
    }

    @Test
    fun gewaehltesFotoLaesstSichTeilen() = share("Foto oder Video auswählen", MomentKind.PHOTO)

    @Test
    fun aufgenommenesFotoLaesstSichTeilen() = share("Foto aufnehmen", MomentKind.PHOTO)

    @Test
    fun aufgenommenesVideoLaesstSichTeilen() = share("Video aufnehmen", MomentKind.VIDEO, prepare = ::cutVideo)

    @Test
    fun gewaehltesVideoLaesstSichTeilen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val film = File(VideoPreparer.folder(context), "gewaehlt.mp4")
        try {
            share("Foto oder Video auswählen", MomentKind.VIDEO, Phone {
                writeTestVideo(film, seconds = 2)
                FileProvider.getUriForFile(context, context.packageName + ".files", film)
            }, ::cutVideo)
        } finally {
            film.delete()
        }
    }

    @Test
    fun nurDieAusgewaehltenBekommenIhn() {
        share("Foto aufnehmen", MomentKind.PHOTO) {
            compose.onNodeWithTag("audience/people").press()
            compose.await("Wähl aus, wer ihn sehen soll.")
            compose.onNodeWithTag("momentSubmit").assertIsNotEnabled()
            awaitTag("person/bob")
            compose.onNodeWithTag("person/bob").press()
            compose.await("Teilen (1)")
        }
        assertEquals(setOf("bob"), moments().map { it.to }.toSet())
    }

    /** Das Bild kommt vielleicht erst aus einer Cloud. Niemand soll davor festsitzen. */
    @Test
    fun zurueckGehtAuchWaehrendDasFotoGeladenWird() {
        container.store.saveContact(Contact("bob"))
        val pipe = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "moment-pipe")
        pipe.delete()
        Os.mkfifo(pipe.path, 384)
        try {
            openSharing(Phone { Uri.fromFile(pipe) })
            compose.await("Foto oder Video auswählen")
            compose.onNodeWithText("Foto oder Video auswählen").press()
            compose.waitUntil(WAIT) { runCatching { compose.onNodeWithTag("momentSources").assertIsNotEnabled() }.isSuccess }
            compose.onNodeWithContentDescription("Zurück").press()
            awaitTag("shareMoment")
        } finally {
            // Lesen und schreiben zugleich blockiert nie und lässt den wartenden Leser los.
            RandomAccessFile(pipe, "rw").close()
            pipe.delete()
        }
    }

    @Test
    fun beiZehnMomentenStehtEsSchonAmAnfang() {
        container.store.saveContact(Contact("bob"))
        repeat(10) { own("m$it") }
        openSharing(Phone())
        compose.await("Du hast schon 10 Momente. Lösch zuerst einen.")
        compose.onNodeWithTag("momentSources").assertIsNotEnabled()
    }

    private fun own(id: String) {
        val now = System.currentTimeMillis()
        val jpeg = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        container.store.saveMoment(StoredMoment(
            "anna", id, Content.Moment(id, MomentAction.SHARE, MomentKind.PHOTO, "c".repeat(43), ByteArray(0), ByteArray(0), jpeg.size, 40, 60, 0, jpeg, ""),
            now, now + Moments.LIFETIME, true, MomentState.SHARED, listOf("bob"),
        ))
    }

    /** Der einzige Kontakt ist versteckt, die Chatliste also leer. */
    @Test
    fun eigenerMomentLaesstSichAuchOhneChatsLoeschen() {
        own("m1")
        api.blobs["c".repeat(43)] = ByteArray(1)
        show()
        awaitTag("ownMoments")
        compose.onNodeWithTag("ownMoments").press()
        awaitTag("moment")
        compose.onNodeWithContentDescription("Löschen").press()
        compose.await("Moment löschen?")
        assertEquals(1, container.store.moments().size)
        compose.onNodeWithTag("confirm").press()
        compose.waitUntil(WAIT) { container.store.moments().isEmpty() && tags("moment") == 0 && api.blobs.isEmpty() }
    }

    private fun openBob() {
        api.addUser("bob")
        container.store.saveContact(Contact("bob"))
        receive("bob", "m1", "Schöne Grüße")
        show()
        awaitTag("moments/bob")
        compose.onNodeWithTag("moments/bob").press()
    }

    /** Springt die Ansicht gerade weiter, darf der Smiley für den einen nicht beim anderen landen. */
    @Test
    fun smileyGehtErstNachEinemAugenblick() {
        openBob()
        compose.mainClock.autoAdvance = false
        try {
            val end = System.currentTimeMillis() + WAIT
            while (tags("momentSmiley") == 0 && System.currentTimeMillis() < end) {
                compose.mainClock.advanceTimeByFrame()
                Thread.sleep(5)
            }
            compose.onAllNodesWithTag("momentSmiley")[0].assertIsNotEnabled()
            compose.mainClock.advanceTimeBy(1_000)
            compose.onAllNodesWithTag("momentSmiley")[0].press()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitUntil(WAIT) { (container.store.messages("bob").singleOrNull()?.content as? Content.Text)?.toMoment == true }
        compose.await("Gesendet")
    }

    @Test
    fun blockierenOhneNetzSagtEs() {
        val gate = CompletableDeferred<Unit>()
        api.onBlock = { gate.await(); throw java.io.IOException("offline") }
        openBob()
        awaitTag("moment")
        compose.onNodeWithContentDescription("Mehr").press()
        compose.await("Kontakt blockieren")
        compose.onNodeWithText("Kontakt blockieren").press()
        awaitTag("confirm")
        compose.onNodeWithTag("confirm").press()
        compose.await("Wird blockiert …")
        gate.complete(Unit)
        awaitTag("momentProblem")
        assertEquals(false, container.store.contact("bob")!!.blocked)
    }
}
