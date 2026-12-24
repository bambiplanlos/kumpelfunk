package de.kumpelfunk.app.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import de.kumpelfunk.app.R
import de.kumpelfunk.core.call.CallState

/** Mitteilungen rund um einen Anruf. Den Klingelton spielt Android, damit „Nicht stören“ und „Lautlos“ gelten. */
class CallNotifications(private val context: Context) {
    init {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(RINGING, context.getString(R.string.channel_calls), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 1_000, 1_000)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(ONGOING, context.getString(R.string.channel_ongoing_call), NotificationManager.IMPORTANCE_LOW),
        )
    }

    /** [name] ist null, wenn niemand sehen soll, wer es ist. */
    fun incoming(name: String?, id: String, video: Boolean = false): Notification {
        val text = if (video) R.string.call_incoming_video else R.string.call_incoming
        val person = person(name, text)
        val builder = NotificationCompat.Builder(context, RINGING)
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(person, hangUp(id), screen(accept = id)))
            .setContentText(context.getString(text))
            .setFullScreenIntent(screen(), true)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            // Falls Android die App anhält und niemand mehr das Klingeln beendet.
            .setTimeoutAfter(RING_MILLIS)
        return common(builder).setPublicVersion(public(RINGING, text)).build()
            // Klingelt weiter, bis jemand reagiert oder der Anruf endet.
            .apply { flags = flags or Notification.FLAG_INSISTENT }
    }

    fun ongoing(name: String?, state: CallState.Call): Notification {
        val builder = NotificationCompat.Builder(context, ONGOING)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(person(name, R.string.call_ongoing), hangUp(state.id)))
            .setContentText(context.getString(R.string.call_ongoing))
        if (state is CallState.Active) builder.setUsesChronometer(true)
            .setWhen(System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - state.since)).setShowWhen(true)
        return common(builder).setPublicVersion(public(ONGOING, R.string.call_ongoing)).build()
    }

    /** Für einen Dienst, dessen Anruf schon wieder vorbei ist. */
    fun over(): Notification = public(ONGOING, R.string.call_ended)

    private fun public(channel: String, text: Int) = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(context.getString(R.string.app_name)).setContentText(context.getString(text)).build()

    private fun common(builder: NotificationCompat.Builder) = builder
        .setSmallIcon(R.drawable.ic_notification)
        .setContentIntent(screen())
        .setCategory(NotificationCompat.CATEGORY_CALL)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setOngoing(true)

    private fun person(name: String?, fallback: Int) =
        Person.Builder().setName(name ?: context.getString(fallback)).setImportant(true).build()

    private fun screen(accept: String? = null) = PendingIntent.getActivity(
        context, if (accept != null) 1 else 0, CallActivity.intent(context, accept), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun hangUp(id: String) = PendingIntent.getService(
        context, 2, Intent(context, CallService::class.java).setAction(CallService.HANG_UP).putExtra(CallService.ID, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val RING_MILLIS = 65_000L
        const val RINGING_ID = 10
        const val ONGOING_ID = 11
        const val RINGING = "calls"
        const val ONGOING = "ongoing-call"
    }
}
