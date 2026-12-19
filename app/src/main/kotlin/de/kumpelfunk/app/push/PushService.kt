package de.kumpelfunk.app.push

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import de.kumpelfunk.app.BuildConfig
import de.kumpelfunk.app.KumpelfunkApp
import kotlinx.coroutines.runBlocking

/** Empfängt nur das leere Wecksignal. Die Nachrichten holt die App danach selbst vom eigenen Server. */
class PushService : FirebaseMessagingService() {
    private val container get() = (application as KumpelfunkApp).container

    override fun onMessageReceived(message: RemoteMessage) {
        // Android hält die App nur wach, solange diese Methode läuft.
        runBlocking { container.onWake() }
    }

    override fun onNewToken(token: String) = container.onPushToken(token)
}

object Push {
    /** Nur mit Konto aufrufen: Vorher soll Google von der App nichts erfahren. */
    fun start(context: Context, onToken: (String) -> Unit, onUnavailable: () -> Unit) {
        if (BuildConfig.FIREBASE_PROJECT.isEmpty()) return onUnavailable()
        initialize(context)
        FirebaseMessaging.getInstance().apply {
            isAutoInitEnabled = true
            // Scheitert bei Werbefiltern, die Firebase sperren, und auf Handys ohne Google-Dienste.
            token.addOnSuccessListener(onToken).addOnFailureListener { onUnavailable() }
        }
    }

    fun initialize(context: Context) {
        if (BuildConfig.FIREBASE_PROJECT.isEmpty() || FirebaseApp.getApps(context).isNotEmpty()) return
        val options = FirebaseOptions.Builder()
            .setProjectId(BuildConfig.FIREBASE_PROJECT)
            .setGcmSenderId(BuildConfig.FIREBASE_SENDER)
            .setApplicationId(BuildConfig.FIREBASE_APP)
            .setApiKey(BuildConfig.FIREBASE_KEY)
            .build()
        FirebaseApp.initializeApp(context, options)
    }

    fun stop(context: Context) {
        if (FirebaseApp.getApps(context).isEmpty()) return
        FirebaseMessaging.getInstance().apply {
            isAutoInitEnabled = false
            deleteToken()
        }
    }
}
