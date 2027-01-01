package de.kumpelfunk.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.Wallpaper
import de.kumpelfunk.core.backup.BackupCode
import de.kumpelfunk.core.backup.BackupUnreadableException
import de.kumpelfunk.core.client.ConnectionState
import java.io.File
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.moments.MomentMedia
import de.kumpelfunk.core.moments.MomentAudience
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.app.video.writeTestVideo
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.net.HttpServerApi
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.currentReactions
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import de.kumpelfunk.core.crypto.ContactCode
import org.junit.runner.RunWith

/**
 * Echte Verbindung statt Attrappe, vor allem für den mit R8 verkleinerten Prüf-Build.
 * Läuft nur mit Testserver auf dem PC: adb reverse tcp:8080 tcp:8080 und -e invite <Code für 5 Personen>.
 */
@RunWith(AndroidJUnit4::class)
class LiveServerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val invite: String? = InstrumentationRegistry.getArguments().getString("invite")

    private fun container(name: String) =
        AppContainer(context, HttpServerApi.create { "http://127.0.0.1:8080" }, "ui-test-live-$name")

    private suspend fun eventually(condition: () -> Boolean) =
        withTimeout(20_000) { while (!condition()) delay(50) }

    @Test
    fun einladungAusDerAppVerbindetBeide(): Unit = runBlocking {
        assumeTrue(invite != null)
        val anna = "anna_" + Random.nextInt(100_000, 999_999)
        val a = container(anna)
        val b = container("neu_" + Random.nextInt(100_000, 999_999))
        try {
            a.client.register(invite!!, anna)
            a.connect()
            val open = a.client.invitation()
            val card = ContactCode.encodeInvitation(anna, a.store.identityKeyPair.publicKey.serialize(), "Anna", open.code, open.secret)
            b.client.signUp(ContactCode.decode(card)!!, "Uwe")
            b.connect()
            val uwe = b.store.username()!!
            eventually { a.store.contact(uwe)?.let { it.listed && !it.request && it.name == "Uwe" } == true }
            assertEquals(true, b.store.contact(anna)!!.verified)
            b.client.sendText(anna, "Bin da")
            eventually { a.store.messages(uwe).any { (it.content as? Content.Text)?.text == "Bin da" } }
        } finally {
            a.disconnect()
            b.disconnect()
        }
    }

    @Test
    fun zweiKontenTauschenTextBildUndSprache(): Unit = runBlocking {
        assumeTrue(invite != null)
        val anna = "anna_" + Random.nextInt(100_000, 999_999)
        val bob = "bob_" + Random.nextInt(100_000, 999_999)
        val a = container(anna)
        val b = container(bob)
        try {
            a.client.register(invite!!, anna)
            b.client.register(invite, bob)
            a.connect()
            b.connect()
            a.client.addContact(bob)

            val text = a.client.sendText(bob, "Glück auf")
            eventually { b.store.messages(anna).any { (it.content as? Content.Text)?.text == "Glück auf" } }
            eventually { a.store.outgoing(text)?.state == MessageState.DELIVERED }

            b.client.sendText(anna, "Danke", replyTo = text)
            eventually { a.store.messages(bob).any { it.content?.replyTo == text } }
            b.client.react(anna, text, "👍")
            eventually { currentReactions(a.store.reactions(bob))[text]?.others == mapOf(bob to "👍") }

            val image = Random.nextBytes(200_000)
            b.client.sendImage(anna, image, 10, 10)
            eventually { a.store.messages(bob).any { it.content is Content.Image } }
            val received = a.store.messages(bob).single { it.content is Content.Image }
            assertContentEquals(image, a.client.loadAttachment(received))

            val audio = Random.nextBytes(30_000)
            a.client.sendVoice(bob, audio, 5_000)
            eventually { b.store.messages(anna).any { it.content is Content.Voice } }
            val voice = b.store.messages(anna).single { it.content is Content.Voice }
            assertContentEquals(audio, b.client.loadAttachment(voice))

            a.deleteAccount()
            b.deleteAccount()
        } finally {
            a.disconnect()
            b.disconnect()
        }
    }

    /** Sicherung in eine echte Datei, neues Handy, altes abgemeldet. */
    @Test
    fun umzugMitSicherung(): Unit = runBlocking {
        assumeTrue(invite != null)
        val anna = "anna_" + Random.nextInt(100_000, 999_999)
        val bob = "bob_" + Random.nextInt(100_000, 999_999)
        val a = container(anna)
        val b = container(bob)
        val phone = container("$anna-neu")
        val file = File(context.cacheDir, "umzug.sicherung")
        try {
            a.client.register(invite!!, anna)
            b.client.register(invite, bob)
            a.connect()
            b.connect()
            a.client.addContact(bob)
            b.client.addContact(anna)
            val image = Random.nextBytes(300_000)
            a.client.sendImage(bob, image, 10, 10)
            a.client.setNickname(bob, "Bob Arbeit")
            a.wallpapers.set(bob, Wallpaper(ChatBackground.PHOTO, dim = 20), byteArrayOf(1, 2, 3))
            eventually { b.store.messages(anna).size == 1 && a.store.outbox().isEmpty() }
            a.store.saveBackupCode(BackupCode.create())
            val code = a.store.backupCode()!!
            a.backup(file::outputStream, file::inputStream)
            assertFailsWith<BackupUnreadableException> { phone.restore(BackupCode.create(), file::inputStream) }
            phone.restore(code, file::inputStream)
            assertTrue(phone.client.restoreAccount())
            phone.connect()
            eventually { a.client.connection.value == ConnectionState.ACCOUNT_REVOKED }
            assertContentEquals(image, phone.client.loadAttachment(phone.store.messages(bob).single()))
            assertEquals("Bob Arbeit", phone.store.contact(bob)!!.nickname)
            assertEquals(20, phone.wallpapers.of(bob).dim)
            // Ein Server vor 1.23 nimmt den Auftrag zu den Clips nicht an. Er wartet dann und darf nichts anderes aufhalten.
            eventually { phone.store.outbox().size <= if (phone.client.moments.clipsAvailable.value) 0 else 1 }
            b.client.sendText(anna, "neues Handy?")
            eventually { phone.store.messages(bob).any { (it.content as? Content.Text)?.text == "neues Handy?" } }
            phone.client.sendText(bob, "ja")
            eventually { b.store.messages(anna).any { (it.content as? Content.Text)?.text == "ja" } }
            phone.deleteAccount()
            // Der Name bleibt nach dem Löschen gesperrt.
            assertEquals("NAME_TAKEN", assertFailsWith<ApiRejected> { phone.client.register(invite, anna) }.code)
            b.deleteAccount()
        } finally {
            for (container in listOf(a, b, phone)) container.disconnect()
            file.delete()
        }
    }

    /** Drei Personen, damit auch der Weg zwischen zwei Mitgliedern dabei ist, die sich nur aus der Gruppe kennen. */
    @Test
    fun gruppeTauschtTextUndBild(): Unit = runBlocking {
        assumeTrue(invite != null)
        val names = listOf("anna", "bob", "carl").map { it + "_" + Random.nextInt(100_000, 999_999) }
        val all = names.map(::container)
        try {
            all.forEachIndexed { n, it -> it.client.register(invite!!, names[n]); it.connect() }
            val (a, b, c) = all
            for (n in 1..2) { a.client.addContact(names[n]); all[n].client.addContact(names[0]) }
            val chat = a.client.createGroup("Wandern", names.drop(1))
            eventually { b.store.groups().size == 1 && c.store.groups().size == 1 }
            val id = a.client.sendText(chat, "Glück auf")
            eventually { a.store.outgoing(id)?.state == MessageState.DELIVERED }
            c.client.sendText(chat, "Bin dabei", replyTo = id)
            eventually { b.store.messages(chat).any { it.sender == names[2] && it.content?.replyTo == id } }
            for (container in listOf(b, c)) container.client.react(chat, id, "👍")
            eventually { currentReactions(a.store.reactions(chat))[id]?.others?.size == 2 }
            val image = Random.nextBytes(100_000)
            b.client.sendImage(chat, image, 10, 10)
            for (container in listOf(a, c)) {
                eventually { container.store.messages(chat).any { it.content is Content.Image } }
                assertContentEquals(image, container.client.loadAttachment(container.store.messages(chat).single { it.content is Content.Image }))
            }
            all.forEach { it.deleteAccount() }
        } finally {
            all.forEach { it.disconnect() }
        }
    }

    @Test
    fun clipGehtVonEinemZumAnderen(): Unit = runBlocking {
        assumeTrue(invite != null)
        val anna = "anna_" + Random.nextInt(100_000, 999_999)
        val bob = "bob_" + Random.nextInt(100_000, 999_999)
        val film = File(context.cacheDir, "live-clip.mp4")
        val a = container(anna)
        val api = HttpServerApi.create { "http://127.0.0.1:8080" }
        val b = AppContainer(context, api, "ui-test-live-$bob")
        try {
            a.client.register(invite!!, anna)
            b.client.register(invite, bob)
            a.connect()
            b.connect()
            a.client.addContact(bob)
            b.client.addContact(anna)
            eventually { a.client.moments.clipsAvailable.value && a.client.moments.people().isNotEmpty() && b.client.moments.people().isNotEmpty() }
            writeTestVideo(film, seconds = 2)
            val id = a.client.moments.share(MomentMedia(MomentKind.CLIP, film.readBytes(), 320, 240, ByteArray(50) { 7 }, 2_000), "Echt", MomentAudience())
            eventually { b.client.moments.visibleClips().any { it.id == id } }
            assertContentEquals(a.client.moments.load(anna, id), b.client.moments.load(anna, id))
            // Die Absage kommt, bevor der Server alles gelesen hat. Sie muss als Absage ankommen, nicht als Abriss.
            val refused = assertFailsWith<ApiRejected> { api.uploadClip(ByteArray(9 * 1024 * 1024)) }
            assertEquals(413, refused.status)
            a.client.moments.delete(id)
            eventually { b.client.moments.visibleClips().isEmpty() }
            a.deleteAccount()
            b.deleteAccount()
        } finally {
            film.delete()
            a.disconnect()
            b.disconnect()
        }
    }

    /** Nur lesend und ohne Anmeldung: prüft TLS und die Fehlerantwort des echten Servers. */
    @Test
    fun echterServerLehntUnangemeldeteAb(): Unit = runBlocking {
        assumeTrue(invite != null)
        assertFailsWith<ApiRejected> { HttpServerApi.create { "https://kumpelfunk.de" }.keyBundle("niemand") }
    }
}
