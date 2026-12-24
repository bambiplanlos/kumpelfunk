package de.kumpelfunk.app.call

import android.Manifest
import android.media.AudioManager
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import de.kumpelfunk.core.call.CallVoice
import java.net.Socket
import java.util.Base64
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Echtes Probegespräch zweier Handys. Läuft nur mit `-e gespraech anrufer|angerufen`, die Signale tauscht der PC aus. */
class CallBetweenPhonesTest {
    @get:Rule val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    @Test
    fun gespraech() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val role = arguments.getString("gespraech")
        assumeTrue(role != null)
        val seconds = arguments.getString("sekunden")?.toInt() ?: 60
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val manager = context.getSystemService(AudioManager::class.java)
        val connected = CompletableDeferred<Unit>()
        var lost = 0
        val audio = CallAudio(context, testRelay(), CallPictures(), object : CallVoice.Events {
            override fun connected() { connected.complete(Unit) }
            override fun lost() { lost++ }
            override fun told(note: String) = Unit
            override fun videoRefused() { Log.i("Anrufprobe", "Gegenüber ohne Bildkanal") }
            override fun cameraLost() = Unit
        })
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        try {
            Socket("127.0.0.1", 9099).use { socket ->
                socket.soTimeout = 60_000
                val input = socket.getInputStream().bufferedReader()
                fun send(text: String) = socket.getOutputStream().write((Base64.getEncoder().encodeToString(text.toByteArray()) + "\n").toByteArray())
                fun receive() = String(Base64.getDecoder().decode(input.readLine()))
                if (role == "anrufer") {
                    send(audio.offer())
                    audio.accept(receive())
                } else {
                    send(audio.answer(receive()))
                }
                withTimeout(15_000) { connected.await() }
                Log.i("Anrufprobe", "verbunden")
                delay(seconds * 1_000L)
                val end = audio.statistics()
                Log.i("Anrufprobe", "${end.packetsReceived} Pakete, ${end.bytes} Byte in $seconds s, Abrisse $lost")
                assertTrue(end.packetsReceived > seconds * 40L)
            }
        } finally {
            audio.close()
            manager.mode = AudioManager.MODE_NORMAL
        }
    }
}
