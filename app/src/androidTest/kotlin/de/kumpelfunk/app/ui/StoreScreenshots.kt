package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import android.os.SystemClock
import androidx.core.telecom.CallEndpointCompat
import de.kumpelfunk.app.call.CallPictures
import de.kumpelfunk.app.call.CallRoute
import de.kumpelfunk.core.call.VideoView
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.ThemeMode
import de.kumpelfunk.app.data.Wallpaper
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.call.CallState
import de.kumpelfunk.core.status.StatusKeys
import de.kumpelfunk.core.status.StatusKind
import de.kumpelfunk.core.status.StatusSlip
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.wire.ServerFrame
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import de.kumpelfunk.app.data.Wallpapers
import de.kumpelfunk.app.video.VideoPreparer
import de.kumpelfunk.app.video.VideoSender
import de.kumpelfunk.app.video.writeTestVideo

/** Bilder für den Play Store mit erfundenen Chats. Läuft nur mit „-e screenshots ja“. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class StoreScreenshots {
    @get:Rule
    val compose = createComposeRule(testContext())
    private val screen = TestScreen(compose)
    private val api = FakeServerApi()
    private val container by lazy { testContainer(api, registeredAs = "steiger_tom") }

    @Before
    fun onlyOnRequest() = assumeTrue(InstrumentationRegistry.getArguments().getString("screenshots") == "ja")

    @After
    fun closeScreen() {
        screen.close()
        File(VideoPreparer.folder(ApplicationProvider.getApplicationContext()), "bild.mp4").delete()
    }

    private fun save(name: String, node: SemanticsNodeInteraction = compose.onRoot()) {
        // Eine geänderte Einstellung kommt erst einen Moment später an.
        repeat(3) {
            Thread.sleep(150)
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        // Das Bild kommt aus dem Fenster und zeigt sonst noch den vorigen Stand.
        Thread.sleep(200)
        val dir = File(ApplicationProvider.getApplicationContext<android.content.Context>().getExternalFilesDir(null), "store").apply { mkdirs() }
        val image = node.captureToImage().asAndroidBitmap()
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
    fun gruppen() {
        val people = listOf("kathrin", "opa_heinz", "lisa_m", "uwe_k")
        for (name in people) container.store.saveContact(Contact(name, "acc", ByteArray(33), name == "kathrin"))
        val group = Group("gruppe-0123456789", "Wanderfreunde", listOf("steiger_tom") + people, "steiger_tom", 1)
        container.store.saveGroup(group)
        fun say(id: String, sender: String?, content: Content, minutesAgo: Int) = container.store.saveMessage(
            StoredMessage(
                id, group.chat, sender == null, content, if (sender == null) MessageState.DELIVERED else MessageState.RECEIVED,
                System.currentTimeMillis() - minutesAgo * 60_000L, true, sender = sender,
            ),
        )
        say("0", null, Content.GroupNotice(Content.GroupChange.JOINED), 50)
        say("1", null, Content.Text("Glück auf! Wer ist am Samstag dabei?"), 48)
        say("2", "kathrin", Content.Text("Ich komme mit."), 40)
        say("3", "kathrin", Content.Text("Und bringe Kuchen 😄"), 39)
        say("4", "opa_heinz", Content.Text("Um neun am Schacht?", replyTo = "1"), 20)
        say("5", null, Content.Text("Genau, um neun."), 12)
        for ((n, name) in people.withIndex()) say("r$n", name, Content.Reaction("5", if (n < 3) "👍" else "❤️"), 5)
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("Wanderfreunde")
        save("g1_liste")
        compose.onNodeWithText("Wanderfreunde").performClick()
        compose.await("Genau, um neun.")
        save("g2_gruppe")
        container.settings.setThemeMode(ThemeMode.DARK)
        save("g3_gruppe_dunkel")
        container.settings.setThemeMode(ThemeMode.LIGHT)
        compose.onNodeWithText("Wanderfreunde").performClick()
        compose.await("Mitglieder")
        save("g4_info")
        compose.onNodeWithText("Leute hinzufügen").performClick()
        compose.await("Keine Kontakte zum Hinzufügen")
        save("g5_hinzufuegen")
        container.store.saveGroup(group.copy(admin = "uwe_k", status = GroupStatus.INVITED))
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Mitglieder")
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Beitreten")
        save("g6_einladung")
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Neuer Chat")
        compose.onNodeWithText("Neuer Chat").performClick()
        compose.await("Neue Gruppe")
        save("g7_neuer_chat")
        compose.onNodeWithText("Neue Gruppe").performClick()
        compose.await("uwe_k")
        compose.onNodeWithText("uwe_k").performClick()
        save("g8_neue_gruppe")
    }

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
        compose.openSettings()
        compose.await("Aussehen")
        save("5_einstellungen")
        container.settings.setThemeMode(ThemeMode.DARK)
        save("6_einstellungen_dunkel")
        compose.onNodeWithTag("tab/chats").performClick()
        compose.await("Passt. Glück auf!")
        save("7_chats_dunkel")
        container.settings.setAccent(Accent.BLUE)
        container.wallpapers.set(null, Wallpaper(ChatBackground.DOTS))
        compose.onNodeWithText("kathrin").performClick()
        compose.await("Wird gemacht. Um drei an der Halde?")
        save("8_chat_dunkel_blau")
    }

    /** Dazu die Zeiten bei großem Verlauf, zu lesen im Bericht des Laufs. */
    @Test
    fun sticker() {
        for (name in listOf("kathrin", "opa_heinz")) container.store.saveContact(Contact(name, "acc", ByteArray(33), true))
        container.store.saveContact(Contact("lager", "acc", ByteArray(33)))
        container.store.transaction { repeat(20_000) { say("lager", "Nachricht $it", own = true, minutesAgo = 90_000) } }
        val group = Group("gruppe-sticker", "Stammtisch", listOf("steiger_tom", "kathrin", "opa_heinz"), "steiger_tom", 1)
        container.store.saveGroup(group)
        fun say(id: String, sender: String?, content: Content, minutesAgo: Int) = container.store.saveMessage(StoredMessage(
            id, group.chat, sender == null, content, if (sender == null) MessageState.DELIVERED else MessageState.RECEIVED, System.currentTimeMillis() - minutesAgo * 60_000L, true, sender = sender,
        ))
        say("1", "opa_heinz", Content.Text("x", sticker = "guten_morgen"), 30)
        say("2", null, Content.Text("x", sticker = "prost"), 20)
        say("3", "kathrin", Content.Text("Wer kommt heute Abend?"), 9)
        say("4", "opa_heinz", Content.Text("x", replyTo = "3", sticker = "unterwegs"), 6)
        say("5", null, Content.Text("x", replyTo = "3", sticker = "glueck_auf"), 2)
        say("r", "kathrin", Content.Reaction("5", "❤️"), 1)
        val start = System.nanoTime()
        kotlinx.coroutines.runBlocking { container.store.observeRecentStickers().first() }
        val read = (System.nanoTime() - start) / 1_000_000
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("Stammtisch")
        save("s0_liste")
        compose.onNodeWithText("Stammtisch").performClick()
        compose.await("Wer kommt heute Abend?")
        for (style in AppStyle.entries) for (dark in listOf(false, true)) {
            container.settings.setStyle(style)
            container.settings.setThemeMode(if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
            container.wallpapers.set(null, Wallpaper(ChatBackground.LAKE))
            save("s1_${style.name.lowercase()}_" + if (dark) "dunkel" else "hell")
        }
        container.settings.setStyle(AppStyle.SEAM)
        container.settings.setThemeMode(ThemeMode.LIGHT)
        compose.waitForIdle()
        val tap = System.nanoTime()
        compose.onNodeWithTag("stickerButton").performClick()
        compose.waitForIdle()
        val open = (System.nanoTime() - tap) / 1_000_000
        save("s2_auswahl_hell")
        container.settings.setThemeMode(ThemeMode.DARK)
        save("s2_auswahl_dunkel")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("stream", "\nZuletzt bei 20.000 Nachrichten: $read ms, Auswahl öffnen: $open ms\n") })
    }

    @Test
    fun hintergruende() {
        for (name in listOf("kathrin", "opa_heinz")) container.store.saveContact(Contact(name, "acc", ByteArray(33), true))
        say("opa_heinz", "Bis später!", false, 30)
        say("kathrin", "Moin! Kommst du am Samstag mit?", false, 14)
        say("kathrin", "Klar, bin dabei. Soll ich Kuchen mitbringen?", true, 12)
        say("kathrin", "Passt. Glück auf!", false, 3)
        val photo = Bitmap.createBitmap(300, 500, Bitmap.Config.ARGB_8888)
        for (y in 0 until 500) for (x in 0 until 300) photo.setPixel(x, y, android.graphics.Color.rgb(x * 255 / 300, y / 2, 180))
        val jpeg = java.io.ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        container.store.savePicture("kathrin", de.kumpelfunk.app.images.profilePicture(jpeg))
        container.client.setPicture(de.kumpelfunk.app.images.profilePicture(jpeg))
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("Passt. Glück auf!")
        save("h1_liste")
        compose.openSettings(SettingsPage.ACCOUNT)
        compose.await("Bild entfernen")
        save("h2_einstellungen")
        compose.back()
        compose.openPage(SettingsPage.APPEARANCE)
        compose.onNodeWithText("Chat-Hintergrund").press()
        compose.await("Übernehmen")
        save("h3_auswahl")
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Aussehen")
        compose.back()
        compose.onNodeWithTag("tab/chats").performClick()
        compose.onNodeWithText("kathrin").performClick()
        compose.await("Moin! Kommst du am Samstag mit?")
        for (dark in listOf(false, true)) {
            container.settings.setThemeMode(if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
            for (background in listOf(ChatBackground.MINE, ChatBackground.FOREST, ChatBackground.LAKE, ChatBackground.MOUNTAINS, ChatBackground.STARS, ChatBackground.WAVES)) {
                container.wallpapers.set(null, Wallpaper(background))
                save("h4_" + background.name.lowercase() + if (dark) "_dunkel" else "_hell")
            }
        }
        container.wallpapers.set("kathrin", Wallpaper(ChatBackground.PHOTO, dim = 20), jpeg)
        save("h5_foto")
        compose.onNodeWithText("kathrin").performClick()
        compose.await("Chat-Hintergrund")
        save("h6_kontakt")
        compose.onNodeWithText("Chat-Hintergrund").press()
        compose.await("Abdunkeln")
        save("h7_auswahl_foto")
    }

    @Test
    fun sicherung() {
        container.store.saveContact(Contact("kathrin", "acc", ByteArray(33), true, nickname = "Kathrin vom Verein"))
        container.store.saveContact(Contact("opa_heinz", "acc", ByteArray(33), true))
        say("opa_heinz", "Bis später!", false, 30)
        say("kathrin", "Moin! Kommst du am Samstag mit?", false, 14)
        container.settings.setBackupReminder(true)
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("Zeit für eine neue Sicherung")
        save("i1_erinnerung")
        compose.onNodeWithText("Kathrin vom Verein").performClick()
        compose.await("Moin! Kommst du am Samstag mit?")
        save("i2_chat")
        compose.onNodeWithText("Kathrin vom Verein").performClick()
        compose.await("Eigener Name")
        save("i3_kontakt")
        compose.onNodeWithText("Eigener Name").press()
        compose.onNodeWithTag("rename").assertExists()
        save("i4_name", compose.onNode(isDialog()))
        compose.onNodeWithText("Abbrechen").press()
        repeat(2) {
            compose.onNodeWithContentDescription("Zurück").performClick()
            compose.waitForIdle()
        }
        compose.await("Zeit für eine neue Sicherung")
        compose.onNodeWithText("Chats sichern").press()
        compose.await("Jetzt sichern")
        save("i5_sichern")
        compose.onNodeWithText("Jetzt sichern").press()
        compose.await("Weiter")
        save("i6_code", compose.onNode(isDialog()))
    }

    @Test
    fun versteckt() {
        for (name in listOf("kathrin", "opa_heinz")) container.store.saveContact(Contact(name, "acc", ByteArray(33), true))
        say("opa_heinz", "Bis später!", false, 30)
        say("kathrin", "Moin! Kommst du am Samstag mit?", false, 14)
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("kathrin")
        compose.onNodeWithText("kathrin").performClick()
        compose.await("Moin! Kommst du am Samstag mit?")
        compose.onNodeWithText("kathrin").performClick()
        compose.await("Chat verstecken")
        save("k1_kontakt")
        compose.onNodeWithText("Chat verstecken").press()
        compose.await("Geheimcode festlegen")
        save("k2_code", compose.onNode(isDialog()))
        compose.onNodeWithTag("code").performTextInput("apfel77")
        compose.onNodeWithTag("codeAgain").performTextInput("apfel77")
        compose.onNodeWithTag("confirm").press()
        compose.await(APP_NAME)
        save("k3_liste")
        compose.onNodeWithContentDescription("Suchen").performClick()
        compose.onNodeWithTag("search").performTextInput("apfel77")
        compose.await("Versteckte Chats")
        compose.await("kathrin")
        save("k4_versteckt")
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await(APP_NAME)
        compose.openSettings(SettingsPage.PRIVACY)
        compose.onNodeWithText("Versteckte Chats").press()
        compose.await("Code vergessen")
        save("k5_erklaerung", compose.onNode(isDialog()))
        compose.onNodeWithText("Code vergessen").press()
        compose.await("Alles Versteckte löschen?")
        save("k6_loeschen", compose.onNode(isDialog()))
    }

    @Test
    fun video() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.cacheDir, "test-video-bild.mp4")
        try {
            writeTestVideo(file, 720, 1280)
            val preparer = VideoPreparer(context)
            val sender = VideoSender()
            val film = kotlinx.coroutines.runBlocking { preparer.prepare(android.net.Uri.fromFile(file), 0, 3_000) }
            container.store.saveContact(Contact("kathrin", "acc", ByteArray(33), true))
            say("kathrin", "Moin! Schick mal das Video von gestern.", false, 14)
            kotlinx.coroutines.runBlocking { container.client.sendVideo("kathrin", film.mp4, film.width, film.height, film.durationMillis, film.preview) }
            screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container); VideoDraft(sender, preparer) { } } } }
            compose.await("kathrin")
            compose.onNodeWithText("kathrin").performClick()
            compose.await("Moin! Schick mal das Video von gestern.")
            save("m1_chat")
            compose.onNodeWithContentDescription("Foto, Video und mehr senden").performClick()
            compose.await("Video aufnehmen")
            save("m2_menue", compose.onNode(androidx.compose.ui.test.isPopup()))
            compose.onNodeWithText("Video aufnehmen").assertExists()
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.runOnUiThread { sender.open(preparer, android.net.Uri.fromFile(file)) }
            compose.await("0:00 bis 0:03 (Länge 0:03)")
            Thread.sleep(500)
            save("m3_auswahl", compose.onNode(isDialog()))
            compose.runOnUiThread { sender.close() }
            compose.waitUntil(WAIT) { compose.count("Senden") == 0 }
            compose.onNodeWithContentDescription("Video").performClick()
            compose.waitUntil(15_000) { compose.count("Speichern") == 1 }
            Thread.sleep(1_000)
            save("m4_abspielen", compose.onNode(isDialog()))
        } finally {
            file.delete()
        }
    }

    @Test
    fun einladung() {
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await(EMPTY)
        compose.onNodeWithTag("tab/contacts").performClick()
        compose.onNodeWithContentDescription("Kontakt hinzufügen").performClick()
        compose.await("Jemanden einladen")
        save("i1_hinzufuegen")
        compose.onNodeWithText("Jemanden einladen").performClick()
        compose.await("Einladung als Bild teilen")
        save("i2_einladung")
    }

    @Test
    fun anmeldung() {
        val fresh = testContainer(FakeServerApi(), registeredAs = null)
        screen.show { KumpelfunkTheme(fresh.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(fresh) } } }
        compose.await("Einladung scannen")
        save("i3_anmeldung")
    }

    @Test
    fun anfrage() {
        container.store.saveContact(de.kumpelfunk.core.store.Contact("fremd", name = "Uwe", request = true))
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("Uwe möchte dir schreiben")
        save("n1_anfrage")
    }

    @Test
    fun kontaktHinzufuegen() {
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { AddContactScreen(container, {}, {}, {}, {}) } } }
        compose.await("Code scannen")
        save("l2_hinzufuegen")
    }

    @Test
    fun einspielen() {
        val fresh = testContainer(FakeServerApi(), registeredAs = null)
        screen.show { KumpelfunkTheme(fresh.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(fresh) } } }
        compose.await("Loslegen")
        save("i7_anmelden")
        compose.onNodeWithText("Sicherung einspielen").press()
        compose.await("Datei auswählen")
        compose.onNodeWithTag("backupCode").performTextInput("123456789012")
        save("i8_einspielen")
    }

    @Test
    fun appHintergrund() {
        for (name in listOf("kathrin", "opa_heinz")) container.store.saveContact(Contact(name, "acc", ByteArray(33), true))
        say("opa_heinz", "Bis später!", false, 30)
        say("kathrin", "Moin! Kommst du am Samstag mit?", false, 14, read = false)
        // Bunt mit harten Kanten: der ungünstigste Fall für die Lesbarkeit.
        val photo = Bitmap.createBitmap(300, 500, Bitmap.Config.ARGB_8888)
        for (y in 0 until 500) for (x in 0 until 300) photo.setPixel(
            x, y, if ((x / 50 + y / 50) % 2 == 0) android.graphics.Color.WHITE else android.graphics.Color.rgb(x * 200 / 300, 20, y / 3),
        )
        val jpeg = java.io.ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("Bis später!")
        for (dark in listOf(false, true)) {
            container.settings.setThemeMode(if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
            val end = if (dark) "_dunkel" else "_hell"
            for (background in listOf(ChatBackground.MINE, ChatBackground.FOREST, ChatBackground.STARS, ChatBackground.DOTS)) {
                container.wallpapers.set(Wallpapers.APP, Wallpaper(background))
                save("j1_" + background.name.lowercase() + end)
            }
            container.wallpapers.set(Wallpapers.APP, Wallpaper(ChatBackground.PHOTO, dim = 65), jpeg)
            save("j2_foto$end")
            compose.openSettings(SettingsPage.APPEARANCE)
            save("j3_einstellungen$end")
            compose.onNodeWithText("App-Hintergrund").press()
            compose.await("Abschwächen")
            save("j4_auswahl$end")
            compose.onNodeWithContentDescription("Zurück").performClick()
            compose.await("App-Hintergrund")
            compose.back()
            compose.onNodeWithTag("tab/chats").performClick()
            compose.await("Bis später!")
        }
    }

    @Test
    fun stile() {
        for ((name, verified) in listOf("kathrin" to true, "opa_heinz" to false, "lisa_m" to false)) {
            container.store.saveContact(Contact(name, "acc", ByteArray(33), verified))
        }
        say("lisa_m", "Danke für die Fotos!", false, 190)
        say("opa_heinz", "Das klappt ja prima 👍", false, 42, read = false)
        say("kathrin", "Moin! Kommst du am Samstag mit?", false, 14)
        say("kathrin", "Klar, bin dabei.", true, 12)
        say("kathrin", "Passt. Glück auf!", false, 3)
        everyStyle { end ->
            compose.await("Passt. Glück auf!")
            save("s1_chats$end")
            compose.onNodeWithText("kathrin").performClick()
            compose.await("Klar, bin dabei.")
            save("s2_chat$end")
            compose.back()
            compose.openSettings()
            save("s3_einstellungen$end")
            compose.openPage(SettingsPage.APPEARANCE)
            save("s4_aussehen$end")
            compose.back()
            compose.onNodeWithTag("tab/chats").performClick()
        }
    }

    /** Die beiden leuchtenden Stile: Start, Chats, Kontakt und ein Chat mit der Neon-Stadt. */
    @Test
    fun leuchten() {
        val store = container.store
        for ((name, title) in listOf("lena_m" to "Lena", "sven_k" to "Sven", "tina_w" to "Tina", "ben_r" to "Ben", "mia_s" to "Mia")) {
            store.saveContact(de.kumpelfunk.core.store.Contact(name, name = title, verified = name == "lena_m"))
        }
        val now = System.currentTimeMillis()
        for (day in 0..29) for (n in 0..(day * 7 % 5)) store.saveMessage(StoredMessage("v$day-$n", "lena_m", n % 2 == 0, Content.Text("Glück auf"), MessageState.RECEIVED, now - day * 86_400_000L - 60_000, true))
        for (n in 1..9) store.saveMessage(StoredMessage("a$n", "lena_m", true, Content.CallNotice(de.kumpelfunk.core.call.EndReason.HANGUP, 60), MessageState.SENT, now - n * 3_600_000L, true))
        say("tina_w", "Bis morgen!", own = true, minutesAgo = 50)
        say("mia_s", "Schau mal, der See ist zugefroren", own = false, minutesAgo = 30)
        say("sven_k", "Grillen wir am Samstag?", own = false, minutesAgo = 12, read = false)
        say("lena_m", "Bin gleich da, setz schon mal Kaffee auf", own = false, minutesAgo = 2)
        container.settings.setStyle(AppStyle.AURORA)
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        for (style in listOf(AppStyle.AURORA, AppStyle.NEON)) {
            container.settings.setStyle(style)
            compose.waitUntil(WAIT) { compose.onAllNodesWithTag("tab/start").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("tab/start").performClick()
            compose.await("Letzte Chats")
            save("neu_${style}_1_start")
            compose.onNodeWithTag("tab/chats").performClick()
            compose.await("Du: Bis morgen!")
            save("neu_${style}_2_chats")
            compose.onNodeWithTag("tab/start").performClick()
            compose.await("Letzte Chats")
            compose.onNodeWithTag("orbit/lena_m").performClick()
            container.wallpapers.set(null, Wallpaper(ChatBackground.NEON_CITY))
            compose.await("Bin gleich da, setz schon mal Kaffee auf")
            save("neu_${style}_4_chat")
            compose.onNodeWithText("Lena").performClick()
            compose.await("Ihr zwei")
            SystemClock.sleep(600)
            compose.waitForIdle()
            save("neu_${style}_3_kontakt")
            compose.back()
            compose.back()
        }
        compose.openSettings(SettingsPage.APPEARANCE)
        save("neu_5_auswahl")
    }

    /** Kalender, Treffen, Glocke und Interessen in 1.21. */
    @Test
    fun treffen() {
        val store = container.store
        val now = System.currentTimeMillis()
        for ((name, title) in listOf("lena_m" to "Lena", "sven_k" to "Sven", "tina_w" to "Tina", "ben_r" to "Ben", "mia_s" to "Mia")) {
            store.saveContact(de.kumpelfunk.core.store.Contact(
                name, name = title, verified = name == "lena_m", addedAt = if (name == "ben_r") now else 0,
                interests = if (name == "lena_m") listOf("Fußball", "Kino", "Angeln") else emptyList(), knowsInterests = true,
            ))
        }
        for (day in 0..59) for (n in 0..(if (day < 30) 3 else 2)) store.saveMessage(StoredMessage("v$day-$n", "lena_m", n % 2 == 0, Content.Text("Glück auf"), MessageState.RECEIVED, now - day * 86_400_000L - 60_000, true))
        val group = de.kumpelfunk.core.store.Group("g1", "Stammtisch", listOf(store.username()!!, "lena_m", "sven_k", "tina_w", "ben_r", "olaf"), "sven_k", 1, status = de.kumpelfunk.core.store.GroupStatus.ACTIVE)
        store.saveGroup(group)
        fun meeting(id: String, chat: String, title: String, days: Long, hour: Int, sign: de.kumpelfunk.core.content.MeetingSign, sender: String? = null, own: Boolean = false, place: String = "") {
            val at = java.time.LocalDate.now().plusDays(days).atTime(hour, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val meeting = de.kumpelfunk.core.content.Meeting(title, at, place, sign)
            store.saveMessage(StoredMessage(id, chat, own, Content.Text(title, meeting = meeting), if (own) MessageState.DELIVERED else MessageState.RECEIVED, now - 600_000, own, sender = sender))
        }
        fun going(id: String, chat: String, who: String, yes: Boolean = true) = store.saveMessage(StoredMessage(
            "a-$id-$who", chat, false, Content.Reaction(id, null, answer = de.kumpelfunk.core.content.Answer(yes)), MessageState.RECEIVED, now - 300_000, true, sender = who.takeIf { chat.startsWith("#") },
        ))
        say("mia_s", "Schau mal, der See ist zugefroren", own = false, minutesAgo = 30)
        meeting("m1", "mia_s", "Kinoabend", 15, 20, de.kumpelfunk.core.content.MeetingSign.CINEMA)
        meeting("m2", "lena_m", "Pizza essen", 13, 19, de.kumpelfunk.core.content.MeetingSign.FOOD, own = true)
        going("m2", "lena_m", "lena_m")
        meeting("m3", group.chat, "Grillabend", 9, 18, de.kumpelfunk.core.content.MeetingSign.GRILL, sender = "sven_k", place = "Grillplatz am See")
        for (who in listOf("lena_m", "tina_w")) going("m3", group.chat, who)
        going("m3", group.chat, "ben_r", yes = false)
        container.settings.setStyle(AppStyle.AURORA)
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        fun tap(tag: String) {
            compose.waitUntil(WAIT) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(tag).performClick()
        }
        for (style in listOf(AppStyle.AURORA, AppStyle.NEON)) {
            container.settings.setStyle(style)
            tap("tab/start")
            compose.await("Nächste Treffen")
            save("neu_${style}_1_start_treffen")
            tap("tab/calendar")
            tap("area/false")
            compose.await("Kinoabend")
            save("neu_${style}_5_kumpels")
            tap("area/true")
            compose.await("Grillabend")
            save("neu_${style}_6_gruppen")
            tap("newMeeting")
            compose.await("Mit wem?")
            // Ohne den Zeiger ins Feld zu setzen, sonst verdeckte die Tastatur die halbe Seite.
            compose.onNodeWithTag("what").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.SetText].let { set ->
                compose.runOnUiThread { set.action!!(androidx.compose.ui.text.AnnotatedString("Grillabend")) }
            }
            tap("sign/GRILL")
            tap("area/true")
            tap("with/#g1")
            compose.await("Auch eine Person, die nicht dein Kontakt ist, sieht das.")
            SystemClock.sleep(600)
            save("neu_${style}_7_anlegen")
            compose.back()
            tap("plan/m3")
            tap("answer/m3/true")
            compose.await("✓ Dabei")
            save("neu_${style}_8_karte")
            tap("answer/m3/true")
            compose.back()
            container.settings.setNewsLooked(0)
            tap("bell")
            compose.await("Neu")
            save("neu_${style}_9_glocke")
            compose.back()
            tap("tab/contacts")
            compose.await("Lena")
            compose.onNodeWithText("Lena").performClick()
            compose.waitUntil(WAIT) { compose.onAllNodesWithTag("messages").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Lena").performClick()
            compose.await("Angeln")
            SystemClock.sleep(600)
            save("neu_${style}_3_kontakt_interessen")
            compose.back()
            compose.back()
        }
    }

    /** Ein gemaltes Winterbild, damit kein echtes gebraucht wird. */
    private fun winter(): ByteArray {
        val image = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(image)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        fun gradient(top: Float, bottom: Float, vararg colors: Int) {
            paint.shader = android.graphics.LinearGradient(0f, top, 0f, bottom, colors, null, android.graphics.Shader.TileMode.CLAMP)
            canvas.drawRect(0f, top, 1200f, bottom, paint)
        }
        gradient(0f, 950f, 0xFF27406F.toInt(), 0xFFE58A6B.toInt(), 0xFFFFD9A0.toInt())
        gradient(950f, 1600f, 0xFFF3C9A8.toInt(), 0xFF8FB4D6.toInt(), 0xFFEAF3FB.toInt())
        paint.shader = null
        paint.color = 0xFFFFF1CC.toInt()
        canvas.drawCircle(820f, 800f, 90f, paint)
        for (x in 0..1200 step 75) {
            val height = 190f + (x * 37 % 170)
            paint.color = if (x % 2 == 0) 0xFF1D2F4A.toInt() else 0xFF2A4163.toInt()
            canvas.drawPath(android.graphics.Path().apply { moveTo(x - 75f, 960f); lineTo(x.toFloat(), 960f - height); lineTo(x + 75f, 960f); close() }, paint)
        }
        return java.io.ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
    }

    /** Einmal ansehen und Umfragen in 1.22. */
    @Test
    fun einmalUndUmfragen() {
        val store = container.store
        val now = System.currentTimeMillis()
        val me = store.username()!!
        for ((name, title) in listOf("lena_m" to "Lena", "sven_k" to "Sven", "tina_w" to "Tina", "ben_r" to "Ben")) store.saveContact(Contact(name, name = title, verified = name == "lena_m"))
        // Ohne sie gälte die eigene Stimme als nicht zugestellt.
        for (name in listOf("lena_m", "sven_k", "tina_w", "ben_r")) api.addUser(name)
        // Steht in einer sichtbaren Gruppe und darf in der Liste nicht auffallen.
        store.saveContact(Contact("geheim", hidden = true))
        val group = Group("g1", "Stammtisch", listOf(me, "lena_m", "sven_k", "tina_w", "ben_r"), "sven_k", 1, status = GroupStatus.ACTIVE).also(store::saveGroup).chat
        val hikers = Group("g2", "Wanderfreunde", listOf(me, "lena_m", "geheim"), "lena_m", 1, status = GroupStatus.ACTIVE).also(store::saveGroup).chat
        store.saveMessage(StoredMessage("w1", hikers, false, Content.Text("Darf man nicht lesen"), MessageState.RECEIVED, now - 120_000, false, sender = "geheim"))
        fun once(id: String, own: Boolean, gone: Boolean, minutesAgo: Int, millis: Int = 0) {
            val (key, data) = de.kumpelfunk.core.crypto.BlobCipher.encrypt(winter())
            val until = now + 86_400_000
            val message = StoredMessage(
                id, "lena_m", own,
                Content.Once(id.repeat(43).take(43), if (gone) ByteArray(0) else key, java.security.MessageDigest.getInstance("SHA-256").digest(data), data.size, 1200, 1600, millis, until = until, gone = gone),
                if (own) MessageState.DELIVERED else MessageState.RECEIVED, now - minutesAgo * 60_000L, true, until,
            )
            api.blobs[id.repeat(43).take(43)] = data
            store.saveMessage(message)
        }
        say("lena_m", "Rate mal, wo ich gerade bin", own = false, minutesAgo = 9)
        once("a", own = false, gone = true, minutesAgo = 8)
        say("lena_m", "Schön da! Ich hab auch was", own = true, minutesAgo = 6)
        once("b", own = true, gone = false, minutesAgo = 5)
        once("c", own = false, gone = false, minutesAgo = 2)
        fun poll(id: String, closed: Boolean = false, own: Boolean = false, many: Boolean = false, question: String, vararg options: String) = store.saveMessage(StoredMessage(
            id, group, own, Content.Text("x", poll = de.kumpelfunk.core.content.Poll(question, options.toList(), many, closed)),
            if (own) MessageState.DELIVERED else MessageState.RECEIVED, now - 400_000, true, sender = if (own) null else "sven_k",
        ))
        fun vote(id: String, who: String, vararg choice: Int) = store.saveMessage(StoredMessage(
            "v-$id-$who", group, false, Content.Reaction(id, null, vote = de.kumpelfunk.core.content.Vote(choice.toList())), MessageState.RECEIVED, now - 300_000, true, sender = who,
        ))
        poll("p1", question = "Was grillen wir?", options = arrayOf("Bratwurst", "Steak", "Gemüsespieße"))
        for ((who, choice) in listOf("sven_k" to 0, "lena_m" to 1, "tina_w" to 0)) vote("p1", who, choice)
        poll("p2", own = true, many = true, question = "Wann passt es euch?", options = arrayOf("Freitag", "Samstag"))
        vote("p2", "ben_r", 0, 1)
        vote("p2", "tina_w", 1)
        val photo = winter()
        val drawn = android.graphics.BitmapFactory.decodeByteArray(photo, 0, photo.size)
        var page by mutableStateOf("app")
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) {
            when (page) {
                "app" -> KumpelfunkRoot(container)
                "foto" -> WithBackdrop(container, false, glow = container.settings.style.value in listOf(AppStyle.AURORA, AppStyle.NEON)) {
                    PhotoPage(PhotoSender.Draft(de.kumpelfunk.app.images.PreparedImage(photo, 1200, 1600), drawn, once = true), {}, {}) {}
                }
                else -> CompositionLocalProvider(LocalNames provides mapOf("lena_m" to "Lena")) {
                    OnceView(OnceViewer.Shown(store.messages("lena_m").last(), store.messages("lena_m").last().content as Content.Once, drawn, null)) {}
                }
            }
        } } }
        fun tap(tag: String) {
            compose.waitUntil(WAIT) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(tag).performClick()
        }
        for (style in listOf(AppStyle.AURORA, AppStyle.NEON, AppStyle.SEAM)) {
            container.settings.setStyle(style)
            page = "app"
            tap("tab/chats")
            compose.await("Wanderfreunde")
            compose.await("Neue Nachricht")
            save("neu122_${style}_1_liste")
            compose.onNodeWithText("Lena").performClick()
            compose.await("Einmal ansehen, antippen")
            save("neu122_${style}_2_einmal_chat")
            compose.back()
            compose.await("Stammtisch")
            compose.onNodeWithText("Stammtisch").performClick()
            compose.await("Was grillen wir?")
            if (style == AppStyle.AURORA) { compose.settle(); tap("vote/p1/1"); compose.await("4 haben abgestimmt"); Thread.sleep(1_500); compose.settle(); compose.await("4 haben abgestimmt") }
            save("neu122_${style}_3_umfrage")
            tap("pollWho/p1")
            compose.waitUntil(WAIT) { compose.onAllNodesWithTag("pollVoters").fetchSemanticsNodes().isNotEmpty() }
            save("neu122_${style}_4_wer_wie", compose.onNode(isDialog()))
            compose.onNodeWithText("OK").performClick()
            compose.onNodeWithContentDescription("Foto, Video und mehr senden").performClick()
            compose.await("Umfrage")
            compose.onNodeWithText("Umfrage").performClick()
            for ((tag, text) in listOf("pollQuestion" to "Wer bringt was mit?", "pollOption/0" to "Salat", "pollOption/1" to "Getränke")) {
                compose.waitUntil(WAIT) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag(tag).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.SetText].let { set ->
                    compose.runOnUiThread { set.action!!(androidx.compose.ui.text.AnnotatedString(text)) }
                }
            }
            SystemClock.sleep(600)
            save("neu122_${style}_5_neue_umfrage")
            compose.back()
            compose.await("Was grillen wir?")
            compose.back()
            page = "foto"
            compose.await("Foto senden")
            save("neu122_${style}_6_foto_senden")
        }
        page = "offen"
        compose.await("Beim Schließen wird es gelöscht")
        save("neu122_7_offen")
    }

    @Test
    fun startbild() = everyStyle { end ->
        compose.await(EMPTY)
        save("s5_start$end")
    }

    /** Neu in 1.17: Sprachnachricht mit Balken und Tempo vor jedem Motiv aus dem Revier. */
    @Test
    fun revier() {
        container.store.saveContact(Contact("kathrin", "acc", ByteArray(33), true))
        say("kathrin", "Moin! Kommst du am Samstag mit?", false, 14)
        for ((id, own) in listOf("v1" to false, "v2" to true)) container.store.saveMessage(
            StoredMessage(
                id, "kathrin", own, Content.Voice("b".repeat(43), ByteArray(32), ByteArray(32), 1, 24_000),
                if (own) MessageState.DELIVERED else MessageState.RECEIVED, System.currentTimeMillis() - 60_000L, true,
            ),
        )
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("kathrin")
        compose.onNodeWithText("kathrin").performClick()
        compose.await("Moin! Kommst du am Samstag mit?")
        val new = ChatBackground.entries.filter { it.ordinal in ChatBackground.HEAPS.ordinal..ChatBackground.HAMMERS.ordinal }
        for (dark in listOf(false, true)) {
            container.settings.setThemeMode(if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
            for (background in new) {
                container.wallpapers.set(null, Wallpaper(background))
                save("r_" + background.name.lowercase() + if (dark) "_dunkel" else "_hell")
            }
        }
    }

    /** In Prüf-Builds heißt die App anders. Auf den Bildern soll stehen, was im Play Store kommt. */
    private class StoreName(base: android.content.Context) : android.content.ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val named = object : android.content.res.Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = if (id == de.kumpelfunk.app.R.string.app_name) "Kumpelfunk" else super.getText(id)
        }
        override fun getResources(): android.content.res.Resources = named
    }

    /** Die Bilder für den Play Store ab 1.18.1, ohne den Platz für die Systemleisten. */
    @Test
    fun playStore() {
        val api = FakeServerApi()
        val container = testContainer(api, registeredAs = "steiger_tom")
        val store = container.store
        val own = ByteArray(32) { 1 }
        val theirs = ByteArray(32) { 2 }
        val people = listOf("kathrin", "opa_heinz", "lisa_m", "uwe_k")
        for (name in people) store.saveContact(Contact(name, "acc-$name", ByteArray(33), name in listOf("kathrin", "uwe_k")))
        var id = 0
        fun say(chat: String, sender: String?, content: Content, minutesAgo: Int, read: Boolean = true, group: Boolean = false) = "p${id++}".also {
            store.saveMessage(
                StoredMessage(
                    it, chat, sender == null, content, if (sender == null) MessageState.DELIVERED else MessageState.RECEIVED,
                    System.currentTimeMillis() - minutesAgo * 60_000L, read, sender = sender.takeIf { group },
                ),
            )
        }
        fun group(id: String, name: String) = Group(id, name, listOf("steiger_tom") + people, "steiger_tom", 1).also(store::saveGroup).chat

        val hikers = group("gruppe-0123456789", "Wanderfreunde")
        fun hike(sender: String?, content: Content, minutesAgo: Int) = say(hikers, sender, content, minutesAgo, group = true)
        val question = hike(null, Content.Text("Glück auf! Wer ist am Samstag dabei?"), 48)
        hike("kathrin", Content.Text("Ich komme mit."), 40)
        hike("kathrin", Content.Text("Und bringe Kuchen 😄"), 39)
        hike("opa_heinz", Content.Text("Um neun am Schacht?", replyTo = question), 28)
        val nine = hike(null, Content.Text("Genau, um neun."), 25)
        hike("uwe_k", Content.Text("Dann bis Samstag!"), 22)
        for ((n, name) in people.withIndex()) hike(name, Content.Reaction(nine, if (n < 3) "👍" else "❤️"), 21)

        val choir = group("gruppe-9876543210", "Bergmannschor")
        say(choir, "uwe_k", Content.Text("Probe ist heute um sieben."), 64, group = true)
        say("lisa_m", "lisa_m", Content.Text("Danke für die Fotos!"), 95)
        say("uwe_k", null, Content.Text("Alles klar, bis morgen."), 130)
        say("opa_heinz", "opa_heinz", Content.Text("Glück auf! Hast du die alten Bilder vom Schacht gefunden?"), 31)
        say("opa_heinz", null, Content.Text("Ja, eine ganze Kiste voll."), 27)
        say("opa_heinz", "opa_heinz", Content.Text("Bring sie am Sonntag mit!"), 20)
        say("opa_heinz", null, Content.Text("Mach ich. Gegen drei?"), 16)
        say("opa_heinz", "opa_heinz", Content.Text("Das klappt ja prima 👍"), 9, read = false)
        say("kathrin", "kathrin", Content.Text("Moin! Kommst du am Samstag mit zum Süßen See?"), 14)
        val cake = say("kathrin", null, Content.Text("Klar, bin dabei. Soll ich Kuchen mitbringen?"), 12)
        val crumble = say("kathrin", "kathrin", Content.Text("Ja! Den mit Streuseln 😄", replyTo = cake), 9)
        say("kathrin", null, Content.Reaction(crumble, "❤️"), 8)
        say("kathrin", "kathrin", Content.Voice("b".repeat(43), ByteArray(32), ByteArray(32), 1, 24_000), 7)
        say("kathrin", null, Content.Text("Wird gemacht. Um drei an der Halde?"), 6)
        say("kathrin", "kathrin", Content.Text("Passt. Glück auf!"), 3, read = false)
        store.saveStatusSharing(true)
        for (name in people) store.saveStatusKeys(StatusKeys(name, own, 0, theirs, 0, null))
        container.wallpapers.set(null, Wallpaper(ChatBackground.MINE, clear = 45))
        container.wallpapers.set(hikers, Wallpaper(ChatBackground.HEAPS))
        container.settings.setThemeMode(ThemeMode.LIGHT)

        var calling by mutableStateOf(false)
        val call = CallState.Active("opa_heinz", "a", true, SystemClock.elapsedRealtime() - 754_000)
        val earpiece = CallRoute.Output(CallEndpointCompat.TYPE_EARPIECE, "")
        val outputs = listOf(earpiece, CallRoute.Output(CallEndpointCompat.TYPE_SPEAKER, ""))
        screen.show {
            val context = LocalContext.current
            CompositionLocalProvider(LocalContext provides androidx.compose.runtime.remember(context) { StoreName(context) }) {
                KumpelfunkTheme(container.settings) {
                    Box(Modifier.fillMaxWidth().height(733.dp).consumeWindowInsets(WindowInsets.systemBars.union(WindowInsets.displayCutout)).testTag("store")) {
                        Surface(Modifier.fillMaxSize()) {
                            if (calling) CallContent(
                                call, call, "opa_heinz", null, false, false, false, outputs, earpiece, CallVideoControls(VideoView(), CallPictures()),
                                {}, {}, {}, {},
                            ) else KumpelfunkRoot(container)
                        }
                    }
                }
            }
        }
        fun shot(name: String) = save(name, compose.onNodeWithTag("store"))

        compose.await("Passt. Glück auf!")
        for ((name, kind) in people.zip(listOf(StatusKind.ONLINE, StatusKind.AWAY, StatusKind.QUIET, StatusKind.ONLINE))) {
            api.frames.trySend(ServerFrame.Slip(name, "acc-$name", StatusSlip(kind, 1, 0).seal(theirs, name, "steiger_tom"), 0))
        }
        compose.waitUntil(WAIT) { container.client.statuses.value.size == people.size }
        shot("p1_chats")

        compose.onNodeWithText("kathrin").performClick()
        compose.await("Wird gemacht. Um drei an der Halde?")
        shot("p2_chat")
        compose.onNodeWithText("kathrin").performClick()
        compose.await("Sicherheit prüfen")
        compose.onNodeWithText("Sicherheit prüfen").performClick()
        compose.waitUntil(WAIT) { compose.count("kathrin ist geprüft.") == 1 }
        Thread.sleep(1_000)
        shot("p7_pruefen")
        repeat(2) {
            compose.back()
            compose.settle()
        }

        compose.await("Wanderfreunde")
        compose.onNodeWithText("Wanderfreunde").performClick()
        compose.await("Genau, um neun.")
        shot("p4_gruppe")
        compose.back()
        compose.await("Bergmannschor")

        container.settings.setQuietUntil(System.currentTimeMillis() + 8 * 3_600_000L)
        compose.openSettings(SettingsPage.STATUS)
        compose.await("Status teilen")
        shot("p3_status")
        container.settings.setQuietUntil(0)
        compose.back()
        compose.openPage(SettingsPage.APPEARANCE)
        compose.await("Chat-Hintergrund")
        shot("p6_aussehen")
        compose.back()
        compose.onNodeWithTag("tab/chats").performClick()
        compose.await("Bergmannschor")

        container.settings.setThemeMode(ThemeMode.DARK)
        container.wallpapers.set("opa_heinz", Wallpaper(ChatBackground.GALLERY))
        compose.onNodeWithText("opa_heinz").performClick()
        compose.await("Mach ich. Gegen drei?")
        shot("p8_dunkel")
        calling = true
        compose.waitUntil(WAIT) { compose.count("Mach ich. Gegen drei?") == 0 }
        shot("p5_anruf")
    }

    /** Himmel, Berge und Wiese in drei Farben, erfunden und ohne echtes Foto. */
    private fun landscape(sky: Int, glow: Int, hills: Int, ground: Int, sun: Boolean): Bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888).also { image ->
        val canvas = android.graphics.Canvas(image)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, 820f, sky, glow, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        paint.shader = null
        if (sun) { paint.color = 0xFFFFE2A0.toInt(); canvas.drawCircle(500f, 560f, 70f, paint) }
        fun shape(color: Int, vararg points: Float) {
            paint.color = color
            val path = android.graphics.Path().apply { moveTo(points[0], points[1]); for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1]); close() }
            canvas.drawPath(path, paint)
        }
        shape(hills, -40f, 900f, 200f, 470f, 380f, 720f, 560f, 520f, 780f, 900f)
        shape(ground, 0f, 830f, 360f, 780f, 720f, 860f, 720f, 1280f, 0f, 1280f)
        shape(0x66FFFFFF, 320f, 800f, 400f, 800f, 520f, 1280f, 180f, 1280f)
    }

    /** Alle Clip-Seiten, mit „-e style NEON“ in dem anderen Stil. */
    @Test
    fun clips() {
        val store = container.store
        val style = AppStyle.valueOf(InstrumentationRegistry.getArguments().getString("style") ?: "AURORA")
        container.settings.setStyle(style)
        api.knowsMoments = true
        api.knowsClips = true
        for (name in listOf("lena_m", "sven_k", "tina_w", "opa_heinz")) { api.addUser(name); store.saveContact(Contact(name)) }
        say("lena_m", "Bis später!", false, 20)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val film = File(VideoPreparer.folder(context), "bild.mp4")
        val scenes = listOf(
            landscape(0xFF16336E.toInt(), 0xFFBFD8F2.toInt(), 0xFF3D5F96.toInt(), 0xFFE9F2FB.toInt(), false),
            landscape(0xFF5A3470.toInt(), 0xFFF28A6A.toInt(), 0xFF3B2A55.toInt(), 0xFF2A2140.toInt(), true),
            landscape(0xFF4C9AD6.toInt(), 0xFFCFEAF8.toInt(), 0xFF3F8A5B.toInt(), 0xFF5FA552.toInt(), true),
        )
        fun clip(owner: String, id: String, scene: Int, text: String, hours: Int, seen: Boolean, own: Boolean = false) {
            writeTestVideo(film, 720, 1280, 4, picture = scenes[scene])
            val mp4 = film.readBytes()
            val (key, data) = de.kumpelfunk.core.crypto.BlobCipher.encrypt(mp4)
            val blob = id.padEnd(43, 'x')
            api.blobs[blob] = data
            val small = java.io.ByteArrayOutputStream().also { Bitmap.createScaledBitmap(scenes[scene], 270, 480, true).compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
            val at = System.currentTimeMillis() - hours * 3_600_000L
            store.saveMoment(de.kumpelfunk.core.moments.StoredMoment(
                owner, id, Content.Moment(
                    id, de.kumpelfunk.core.content.MomentAction.SHARE, de.kumpelfunk.core.content.MomentKind.CLIP, blob, key,
                    java.security.MessageDigest.getInstance("SHA-256").digest(data), 5_200_000.takeIf { owner == "sven_k" } ?: mp4.size, 720, 1280, 4_000, small, text,
                ),
                at, at + de.kumpelfunk.core.moments.Moments.CLIP_LIFETIME, seen, if (own) de.kumpelfunk.core.moments.MomentState.SHARED else de.kumpelfunk.core.moments.MomentState.RECEIVED,
                if (own) listOf("lena_m", "sven_k") else emptyList(),
            ))
        }
        clip("lena_m", "a1", 0, "Erste Abfahrt des Jahres! 🎿", 1, false)
        clip("sven_k", "a2", 1, "Abends am See", 5, false)
        clip("tina_w", "a3", 2, "Sonntagsrunde", 30, true)
        clip("steiger_tom", "b1", 2, "Runde um den See 🚴", 0, true, own = true)
        clip("steiger_tom", "b2", 1, "Zelten", 72, true, own = true)
        val net = kotlinx.coroutines.flow.MutableStateFlow(de.kumpelfunk.app.data.Net.FREE)
        val gallery = object : androidx.activity.result.ActivityResultRegistry(), androidx.activity.result.ActivityResultRegistryOwner {
            override val activityResultRegistry get() = this
            override fun <I, O> onLaunch(requestCode: Int, contract: androidx.activity.result.contract.ActivityResultContract<I, O>, input: I, options: androidx.core.app.ActivityOptionsCompat?) {
                val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", film)
                android.os.Handler(android.os.Looper.getMainLooper()).post { dispatchResult(requestCode, uri) }
            }
        }
        screen.show {
            CompositionLocalProvider(LocalNet provides { net }, androidx.activity.compose.LocalActivityResultRegistryOwner provides gallery) {
                KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } }
            }
        }
        fun tap(tag: String) {
            compose.waitUntil(WAIT) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(tag).press()
        }
        fun shot(name: String, dialog: Int? = null) = save(
            "neu123_${style}_$name", if (dialog == null) compose.onRoot() else compose.onAllNodes(isDialog())[dialog],
        )
        tap("clip/a1")
        compose.waitUntil(WAIT) { store.moment("lena_m", "a1")!!.seen }
        // Die Uhr im Test läuft nicht von selbst, sonst stünde der Balken bei null.
        repeat(8) { Thread.sleep(200); compose.mainClock.advanceTimeBy(250) }
        shot("2_ansehen", 0)
        compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Smiley"))[0].press()
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("clipSmiley").fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(600)
        shot("3_antworten", 1)
        compose.runOnUiThread { container.settings.setStyle(style) }
        store.saveMoment(store.moment("lena_m", "a1")!!.copy(seen = false))
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("clipSmiley").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("Zurück").press()
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("clipsRow").fetchSemanticsNodes().isNotEmpty() }
        compose.scrollTo(compose.onNodeWithTag("shareClip"))
        shot("1_start")
        tap("ownClips")
        compose.await("noch 4 Tage")
        shot("5_meine")
        compose.back()
        net.value = de.kumpelfunk.app.data.Net.COSTS
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("clip/a2").fetchSemanticsNodes().isNotEmpty() }
        container.client.moments.trimClips(0)
        store.moment("sven_k", "a2")!!.let { store.saveMoment(it.copy(seen = true)) }
        container.client.moments.trimClips(0)
        tap("clip/a2")
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("clipTap").fetchSemanticsNodes().isNotEmpty() }
        shot("6_mobil", 0)
        compose.onNodeWithContentDescription("Zurück").press()
        tap("shareClip")
        writeTestVideo(film, 720, 1280, 24, picture = scenes[2])
        compose.await("Video auswählen")
        compose.onNodeWithText("Video auswählen").press()
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("clipText").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("clipText").performTextInput("Runde um den See")
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("clipSubmit").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnUiThread { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).forEach { it.currentFocus?.clearFocus() } }
        // Die Bildchen im Streifen kommen nacheinander.
        repeat(20) { Thread.sleep(300); compose.mainClock.advanceTimeBy(100) }
        shot("4_teilen")
        compose.scrollTo(compose.onNodeWithTag("clipSubmit"))
        shot("4_teilen_unten")
        film.delete()
    }

    private fun everyStyle(block: (String) -> Unit) {
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        for (style in AppStyle.entries) for (dark in listOf(false, true)) {
            container.settings.setStyle(style)
            container.settings.setThemeMode(if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
            block("_" + style.name.lowercase() + if (dark) "_dunkel" else "_hell")
        }
    }
}
