package de.kumpelfunk.app

import android.app.Application
import android.os.SystemClock
import de.kumpelfunk.app.call.CallService
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.push.Push
import de.kumpelfunk.app.security.AppLock
import de.kumpelfunk.app.security.HiddenDoor
import kotlin.concurrent.thread
import de.kumpelfunk.app.video.VideoPreparer

class KumpelfunkApp : Application() {
    /** Erster Zugriff öffnet die Datenbank und gehört deshalb nicht in den UI-Thread. */
    val container: AppContainer by lazy {
        AppContainer(this, door = door, lock = lock).apply {
            startPush = { Push.start(this@KumpelfunkApp, ::onPushToken, ::onPushUnavailable) }
            showCall = { CallService.start(this@KumpelfunkApp, it) }
            stopPush = { Push.stop(this@KumpelfunkApp) }
        }
    }

    val lock = AppLock(SystemClock::elapsedRealtime)
    val door = HiddenDoor(SystemClock::elapsedRealtime)

    override fun onCreate() {
        super.onCreate()
        thread { VideoPreparer.removeLeftovers(this) }
        // Weckt Google die App, muss Firebase schon bereit sein. Ohne Konto bleibt es beim bloßen Einrichten.
        Push.initialize(this)
    }
}
