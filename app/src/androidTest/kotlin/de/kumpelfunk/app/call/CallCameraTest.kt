package de.kumpelfunk.app.call

import android.Manifest
import android.annotation.SuppressLint
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.rule.GrantPermissionRule
import de.kumpelfunk.core.call.CallVoice
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/** Mit der echten Kamera des Handys. Der Bildschirm muss an und die Test-App zu sehen sein, sonst sperrt Android die Kamera. */
class CallCameraTest {
    @get:Rule val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
    @get:Rule val screen = androidx.test.ext.junit.rules.ActivityScenarioRule(androidx.activity.ComponentActivity::class.java)

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("Kameratest").apply { start() }
    private val handler = Handler(thread.looper)
    private val busy = ConcurrentHashMap.newKeySet<String>()
    private val watcher = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(id: String) { busy.remove(id) }
        override fun onCameraUnavailable(id: String) { busy.add(id) }
    }
    private val pictures = CallPictures()
    private val lost = CompletableDeferred<Unit>()

    private inner class End : CallVoice.Events {
        val connected = CompletableDeferred<Unit>()
        override fun connected() { connected.complete(Unit) }
        override fun lost() = Unit
        override fun told(note: String) = Unit
        override fun videoRefused() = Unit
        override fun cameraLost() { lost.complete(Unit) }
    }

    @Before fun before() = manager.registerAvailabilityCallback(watcher, handler)
    @After fun after() {
        manager.unregisterAvailabilityCallback(watcher)
        thread.quitSafely()
    }

    private fun voice(end: End = End()) = CallAudio(context, testRelay(), pictures, end)
    private suspend fun until(what: String, millis: Long = 3_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + millis
        while (!condition()) {
            assertTrue(System.currentTimeMillis() < end, "nicht eingetreten: $what")
            delay(20)
        }
    }

    @Test
    fun ausGibtDieKameraFrei() = runBlocking {
        val voice = voice()
        try {
            repeat(3) {
                voice.camera(true)
                // WebRTC meldet das erste Bild, kurz bevor es das weitergibt.
                until("Bild") { pictures.own.frames.value > 0 }
                until("belegt") { busy.isNotEmpty() }
                voice.camera(false)
                until("frei") { busy.isEmpty() }
            }
            voice.camera(true)
        } finally {
            voice.close()
        }
        until("frei nach dem Ende") { busy.isEmpty() }
    }

    @Test
    fun schliessenWaehrendDesOeffnensGibtSieFrei() = runBlocking {
        for (wait in listOf(0L, 50, 150, 300, 600)) {
            val voice = voice()
            val opening = launch(Dispatchers.IO) { voice.camera(true) }
            delay(wait)
            opening.cancelAndJoin()
            voice.close()
            delay(700)
            until("frei nach $wait ms") { busy.isEmpty() }
        }
    }

    @Test
    fun wechselnLiefertWiederBilder() = runBlocking {
        val voice = voice()
        try {
            voice.camera(true)
            assertTrue(pictures.front.value)
            for (front in listOf(false, true)) {
                voice.switchCamera()
                withTimeout(5_000) { pictures.front.first { it == front } }
                val before = pictures.own.frames.value
                until("Bilder von front=$front") { pictures.own.frames.value > before + 5 }
            }
        } finally {
            voice.close()
        }
        until("frei") { busy.isEmpty() }
    }

    @SuppressLint("MissingPermission")
    @Test
    fun andereAppNimmtDieKamera() = runBlocking {
        val voice = voice()
        var other: CameraDevice? = null
        try {
            voice.camera(true)
            until("belegt") { busy.isNotEmpty() }
            manager.openCamera(busy.first(), object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) { other = camera }
                override fun onDisconnected(camera: CameraDevice) = camera.close()
                override fun onError(camera: CameraDevice, error: Int) = camera.close()
            }, handler)
            withTimeout(5_000) { lost.await() }
            voice.camera(false)
        } finally {
            other?.close()
            voice.close()
        }
    }

    @Test
    fun kleinHaeltDieGrenze() = runBlocking {
        val ends = listOf(End(), End())
        val far = CallPictures()
        val caller = voice(ends[0])
        val callee = CallAudio(context, testRelay(), far, ends[1])
        var width = 0
        val sink = VideoSink { frame: VideoFrame -> width = maxOf(width, frame.rotatedWidth, frame.rotatedHeight) }
        try {
            caller.accept(callee.answer(caller.offer()))
            withTimeout(10_000) { ends.forEach { it.connected.await() } }
            caller.camera(true)
            for ((small, limit, size) in listOf(Triple(true, 500_000, 480), Triple(false, 1_250_000, 960))) {
                caller.send(on = true, small = small)
                delay(3_000)
                width = 0
                far.peer.show(sink)
                val start = callee.statistics().bytes
                val pictures = far.peer.frames.value
                delay(10_000)
                val rate = (callee.statistics().bytes - start) * 8 / 10
                Log.i("Anrufprobe", "klein=$small: $rate bit/s, ${(far.peer.frames.value - pictures) / 10} Bilder/s, längste Seite $width")
                assertTrue(rate in 30_000..limit, "Datenrate $rate")
                assertTrue(width in 1..size, "Größe $width")
            }
        } finally {
            caller.close()
            callee.close()
        }
    }
}

/** Ohne Kameraerlaubnis. Eigene Klasse, denn eine erteilte Erlaubnis lässt sich im Testlauf nicht zurücknehmen. */
class CallCameraDeniedTest {
    @get:Rule val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    @Test
    fun ohneErlaubnisScheitertNurDieKamera() = runBlocking<Unit> {
        val context = object : android.content.ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun checkSelfPermission(name: String) =
                if (name == Manifest.permission.CAMERA) android.content.pm.PackageManager.PERMISSION_DENIED else super.checkSelfPermission(name)
        }
        val pictures = CallPictures()
        val voice = CallAudio(context, testRelay(), pictures, object : CallVoice.Events {
            override fun connected() = Unit
            override fun lost() = Unit
            override fun told(note: String) = Unit
            override fun videoRefused() = Unit
            override fun cameraLost() = Unit
        }, { source, onLost -> CallCamera(context, pictures, source, onLost) })
        try {
            assertFailsWith<CallFailedException> { voice.camera(true) }
            assertTrue("a=candidate" in voice.offer())
        } finally {
            voice.close()
        }
    }
}
