package de.kumpelfunk.app.call

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.telecom.CallEndpointCompat
import de.kumpelfunk.app.KumpelfunkApp
import de.kumpelfunk.core.call.CallState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Hält die App während eines Anrufs am Leben. Vorher und nachher läuft kein Dienst. */
class CallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications by lazy { CallNotifications(this) }
    private val container get() = (application as KumpelfunkApp).container
    private var watching: Job? = null
    private var latest = 0
    private var route: Job? = null
    private var accompanied: String? = null
    private var tone: ToneGenerator? = null
    private var awake: PowerManager.WakeLock? = null
    private var dark: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latest = startId
        if (intent?.action == HANG_UP) {
            intent.getStringExtra(ID)?.let(container.calls::hangUp)
            // Wurde die App inzwischen beendet, räumt sonst niemand das Klingeln weg.
            if (watching == null) getSystemService(NotificationManager::class.java).cancel(CallNotifications.RINGING_ID)
            if (watching == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        // Android verlangt nach dem Start in jedem Fall eine Mitteilung, auch wenn der Anruf schon vorbei ist.
        val state = container.calls.state.value
        foreground(state, null)
        if (watching == null) watching = scope.launch { container.calls.state.collect(::follow) }
        else scope.launch { follow(container.calls.state.value) }
        return START_NOT_STICKY
    }

    private suspend fun follow(state: CallState) {
        if (state !is CallState.Call || state is CallState.Ended) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java).cancel(CallNotifications.RINGING_ID)
            // Kam inzwischen schon der nächste Anruf, läuft der Dienst weiter.
            stopSelf(latest)
            return
        }
        if (accompanied != state.id) {
            accompanied = state.id
            keepAwake()
            val before = route
            route = scope.launch {
                // Sonst räumt der alte Anruf dem neuen die Tonwahl weg.
                before?.cancelAndJoin()
                container.callRoute.accompany(state)
            }
            scope.launch {
                combine(container.calls.state, container.callRoute.current) { now, output ->
                    now is CallState.Call && now !is CallState.Incoming && now !is CallState.Ended &&
                        (output == null || output.type == CallEndpointCompat.TYPE_EARPIECE)
                }.collect(::darkAtEar)
            }
        }
        ringBack(state is CallState.Calling && state.ringing)
        show(state)
    }

    private suspend fun show(state: CallState) {
        if (state !is CallState.Call || state is CallState.Ended) return
        val name = withContext(Dispatchers.IO) { container.callName(state, forNotification = true) }
        if (container.calls.state.value === state) foreground(state, name)
    }

    private fun foreground(state: CallState, name: String?) {
        val incoming = state is CallState.Incoming
        val notification = when (state) {
            is CallState.Incoming -> notifications.incoming(name, state.id, state.video)
            is CallState.Ended, CallState.Idle -> notifications.over()
            is CallState.Call -> notifications.ongoing(name, state)
        }
        val id = if (incoming) CallNotifications.RINGING_ID else CallNotifications.ONGOING_ID
        val phone = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
        val microphone = !incoming && state is CallState.Call && state !is CallState.Ended &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // Das Mikrofon erlaubt Android nur, während man die App sieht. Angenommen am Kopfhörer bleibt es beim Anruf allein.
        if (microphone && start(id, notification, phone or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)) return
        if (!start(id, notification, phone) && incoming) getSystemService(NotificationManager::class.java).notify(id, notification)
    }

    private fun start(id: Int, notification: Notification, type: Int) = try {
        ServiceCompat.startForeground(this, id, notification, type)
        true
    } catch (e: SecurityException) {
        Log.w("Anruf", "Dienst ohne Typ $type")
        false
    } catch (e: IllegalStateException) {
        Log.w("Anruf", "Dienst nicht erlaubt")
        false
    }

    /** Freizeichen, sobald es beim anderen wirklich klingelt. */
    private fun ringBack(on: Boolean) {
        if (on == (tone != null)) return
        tone?.release()
        tone = if (on) try {
            ToneGenerator(AudioManager.STREAM_VOICE_CALL, 60).apply { startTone(ToneGenerator.TONE_SUP_RINGTONE) }
        } catch (_: RuntimeException) {
            null
        } else null
    }

    private fun keepAwake() {
        if (awake != null) return
        awake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kumpelfunk:call").apply { acquire(MAX_CALL_MILLIS) }
    }

    /** Am Ohr geht der Bildschirm aus, sonst legt die Wange auf. */
    @SuppressLint("WakelockTimeout")
    private fun darkAtEar(on: Boolean) {
        val power = getSystemService(PowerManager::class.java)
        if (!power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
        val lock = dark ?: power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "kumpelfunk:ear").also { dark = it }
        if (on && !lock.isHeld) lock.acquire(MAX_CALL_MILLIS)
        if (!on && lock.isHeld) lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
    }

    override fun onDestroy() {
        scope.cancel()
        tone?.release()
        awake?.takeIf { it.isHeld }?.release()
        dark?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        const val HANG_UP = "hang-up"
        const val ID = "id"

        /** So lange gilt auch der Zugang zum Vermittler. */
        private const val MAX_CALL_MILLIS = 4 * 60 * 60 * 1000L

        /** Auch noch einmal beim Annehmen: Erst dann darf der Dienst das Mikrofon benutzen. */
        fun start(context: Context, call: CallState.Call) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, CallService::class.java))
            } catch (e: IllegalStateException) {
                // Nach einem Weckruf ist der Start erlaubt, beim bloßen Nachsehen im Hintergrund nicht. Dann klingelt nur die Mitteilung.
                Log.w("Anruf", "Dienst nicht erlaubt")
                if (call is CallState.Incoming) context.getSystemService(NotificationManager::class.java)
                    .notify(CallNotifications.RINGING_ID, CallNotifications(context).incoming(null, call.id, call.video))
            }
        }
    }
}
