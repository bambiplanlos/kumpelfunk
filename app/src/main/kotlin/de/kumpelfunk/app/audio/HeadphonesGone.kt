package de.kumpelfunk.app.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.core.content.ContextCompat

/** Ruft [action] im Hauptthread, wenn die Kopfhörer weg sind. Sonst liefe Privates laut weiter. Gilt bis zum Schließen. */
fun onHeadphonesGone(context: Context, action: () -> Unit): AutoCloseable {
    val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = action()
    }
    // Solange noch nichts zu hören ist, meldet Android das womöglich nicht. Dann zählt, dass ein Ausgang verschwindet.
    val removed = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) { if (devices.any { it.isSink }) action() }
    }
    val manager = context.getSystemService(AudioManager::class.java)
    ContextCompat.registerReceiver(
        context, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    manager.registerAudioDeviceCallback(removed, null)
    return AutoCloseable {
        context.unregisterReceiver(unplugged)
        manager.unregisterAudioDeviceCallback(removed)
    }
}
