package de.kumpelfunk.app.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import de.kumpelfunk.app.KumpelfunkApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Weckt die App, um an ein Treffen zu erinnern. Der Wecker sagt nur, dass nachzusehen ist, nicht woran. Android darf ihn
 * etwas verschieben, dafür braucht er keine Berechtigung. Einen Neustart übersteht er nicht, deshalb meldet sich
 * das System auch danach hier, ebenso nach einem Update und wenn jemand die Uhr stellt.
 */
class MeetingAlarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                (context.applicationContext as KumpelfunkApp).container.checkReminders()
            } catch (_: RuntimeException) {
                // Lässt sich gerade nichts lesen, soll die App nicht abstürzen. Beim nächsten Öffnen wird neu geplant.
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** null nimmt ihn zurück. */
        fun set(context: Context, at: Long?) {
            val alarms = context.getSystemService(AlarmManager::class.java)
            val intent = PendingIntent.getBroadcast(context, 0, Intent(context, MeetingAlarm::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            if (at == null) alarms.cancel(intent) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }
}
