package de.kumpelfunk.app.call

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.telecom.DisconnectCause
import android.util.Log
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallsManager
import de.kumpelfunk.core.call.CallState
import de.kumpelfunk.core.call.Calls
import de.kumpelfunk.core.call.EndReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Meldet das Gespräch bei Android an. Dadurch weiß das Handy, dass telefoniert wird, und Kopfhörer, Uhr und
 * das normale Telefon spielen mit. Android erfährt dabei nicht, wer anruft.
 */
class CallRoute(private val context: Context, private val calls: Calls) {
    /** [endpoint] fehlt, wenn Android die Anmeldung nicht unterstützt und die App selbst umschaltet. */
    data class Output(val type: Int, val name: String, val endpoint: CallEndpointCompat? = null)

    private val outputState = MutableStateFlow<List<Output>>(emptyList())
    private val currentState = MutableStateFlow<Output?>(null)
    private val wishes = Channel<Output>(Channel.CONFLATED)
    private val audio = context.getSystemService(AudioManager::class.java)

    val outputs: StateFlow<List<Output>> = outputState.asStateFlow()
    val current: StateFlow<Output?> = currentState.asStateFlow()

    fun select(output: Output) { wishes.trySend(output) }

    /** Läuft, solange der Anruf [call] besteht. */
    suspend fun accompany(call: CallState.Call) {
        wishes.tryReceive()
        try {
            register(call)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Anruf", "ohne Android-Anmeldung: ${e.javaClass.simpleName}")
        }
        try {
            // Hat Android den Anruf nicht angenommen, geht es auch so weiter.
            if (runs(calls.state.value, call.id)) alone(call.id)
        } finally {
            outputState.value = emptyList()
            currentState.value = null
        }
    }

    private fun runs(state: CallState, id: String) = state is CallState.Call && state !is CallState.Ended && state.id == id

    private suspend fun register(call: CallState.Call) {
        val manager = CallsManager(context)
        manager.registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE)
        val attributes = CallAttributesCompat(
            "Kumpelfunk", Uri.parse("sip:anruf"),
            if (call.outgoing) CallAttributesCompat.DIRECTION_OUTGOING else CallAttributesCompat.DIRECTION_INCOMING,
            CallAttributesCompat.CALL_TYPE_AUDIO_CALL, 0,
        )
        manager.addCall(
            attributes,
            onAnswer = {
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) calls.accept(call.id)
                // Am Kopfhörer lässt sich nicht nach dem Mikrofon fragen. Lässt Android den Bildschirm nicht auf, klingelt es weiter.
                else context.startActivity(CallActivity.intent(context, call.id))
            },
            onDisconnect = { calls.hangUp(call.id) },
            onSetActive = { },
            // Ein anderes Gespräch hat Vorrang. Halten gibt es nicht, also ist hier Schluss.
            onSetInactive = { calls.hangUp(call.id) },
        ) {
            launch { currentCallEndpoint.collect { currentState.value = it.output() } }
            launch { availableEndpoints.collect { list -> outputState.value = list.map { it.output() } } }
            launch { loudOnce(call.id) }
            launch { for (wish in wishes) wish.endpoint?.let { requestEndpointChange(it) } }
            launch {
                var reported = false
                val last = calls.state.first { state ->
                    val ready = if (call.outgoing) state is CallState.Active else state is CallState.Connecting || state is CallState.Active
                    if (!reported && ready && runs(state, call.id)) {
                        reported = true
                        if (call.outgoing) setActive() else answer(CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
                    }
                    !runs(state, call.id)
                }
                disconnect(DisconnectCause(cause(last, reported, call.outgoing)))
            }
        }
    }

    private fun cause(last: CallState, spoken: Boolean, outgoing: Boolean) = when {
        !spoken && !outgoing -> DisconnectCause.MISSED
        (last as? CallState.Ended)?.reason == EndReason.DECLINED -> DisconnectCause.REJECTED
        else -> DisconnectCause.LOCAL
    }

    /** Video hält man vor sich, nicht ans Ohr. Einmal je Anruf, danach gilt, was man selbst wählt. */
    private suspend fun loudOnce(id: String) {
        calls.loud.first { it == id }
        val list = outputState.first { it.isNotEmpty() }
        val headphones = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES }
        val speaker = speakerFor(list, headphones) ?: return
        repeat(3) {
            select(speaker)
            // Bevor der Anruf richtig angemeldet ist, lehnt Android die Umschaltung manchmal ab.
            if (withTimeoutOrNull(1_000) { currentState.first { it?.type == speaker.type } } != null) return
        }
    }

    private fun CallEndpointCompat.output() = Output(type, name.toString(), this)

    @Suppress("DEPRECATION")
    private suspend fun alone(id: String) {
        val earpiece = Output(CallEndpointCompat.TYPE_EARPIECE, "")
        val speaker = Output(CallEndpointCompat.TYPE_SPEAKER, "")
        outputState.value = listOf(earpiece, speaker)
        currentState.value = earpiece
        // Vor dem Annehmen soll es noch klingeln dürfen.
        calls.state.first { it !is CallState.Incoming }
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        try {
            kotlinx.coroutines.coroutineScope {
                val switching = launch {
                    for (wish in wishes) {
                        audio.isSpeakerphoneOn = wish.type == CallEndpointCompat.TYPE_SPEAKER
                        currentState.value = wish.copy(endpoint = null)
                    }
                }
                val loud = launch { loudOnce(id) }
                calls.state.first { !runs(it, id) }
                switching.cancel()
                loud.cancel()
            }
        } finally {
            audio.isSpeakerphoneOn = false
            audio.mode = AudioManager.MODE_NORMAL
        }
    }

    companion object {
        private val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
        )

        /** Der Lautsprecher, außer es sind Kopfhörer oder eine Freisprechanlage da. */
        fun speakerFor(outputs: List<Output>, headphones: Boolean): Output? =
            if (headphones || outputs.any { it.type == CallEndpointCompat.TYPE_WIRED_HEADSET || it.type == CallEndpointCompat.TYPE_BLUETOOTH }) null
            else outputs.firstOrNull { it.type == CallEndpointCompat.TYPE_SPEAKER }
    }
}
