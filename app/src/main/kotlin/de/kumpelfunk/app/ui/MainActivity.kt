package de.kumpelfunk.app.ui

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import de.kumpelfunk.app.KumpelfunkApp
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.security.UnlockRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
    private val lock get() = (application as KumpelfunkApp).lock
    private val door get() = (application as KumpelfunkApp).door
    private var deviceSecure by mutableStateOf(false)
    private val openChat = mutableStateOf<String?>(null)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private lateinit var unlockRequest: UnlockRequest
    private val systemUnlock = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (unlockRequest.answered(it.resultCode == RESULT_OK)) lock.onUnlocked()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openChat.value = intent.getStringExtra(EXTRA_CHAT)
        val askedAt = savedInstanceState?.takeIf { it.containsKey(STATE_ASKED_AT) }?.getLong(STATE_ASKED_AT)
        unlockRequest = UnlockRequest(SystemClock::elapsedRealtime, askedAt)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            val container by produceState<AppContainer?>(null) {
                value = withContext(Dispatchers.IO) { (application as KumpelfunkApp).container }
                value?.let { askForNotifications(it) }
            }
            val tooLate by unlockRequest.tooLate.collectAsStateWithLifecycle()
            KumpelfunkTheme(container?.settings) {
                Surface(Modifier.fillMaxSize()) {
                    container?.let { AppGate(it, lock, deviceSecure, openChat, tooLate, (application as KumpelfunkApp).shared, ::authenticate) }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        deviceSecure = getSystemService(KeyguardManager::class.java).isDeviceSecure
        lock.onForeground()
        unlockRequest.onStart()
        door.onReturn()
        reportVisible(true)
    }

    override fun onResume() {
        super.onResume()
        // Derselbe Thread wie bei [reportVisible], also immer nach dem „sichtbar“ aus onStart.
        lifecycleScope.launch(visibility + NonCancellable) { (application as KumpelfunkApp).container.checkPresence() }
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        lock.onBackground()
        door.onLeave()
        reportVisible(false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        unlockRequest.askedAt?.let { outState.putLong(STATE_ASKED_AT, it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openChat.value = intent.getStringExtra(EXTRA_CHAT)
    }

    private fun reportVisible(visible: Boolean) {
        // Ein einziger Thread, damit sich „sichtbar“ und „weg“ nicht überholen.
        lifecycleScope.launch(visibility + NonCancellable) {
            (application as KumpelfunkApp).container.setVisible(visible)
        }
    }

    /** Einmal fragen, sobald es ein Konto gibt. Danach geht es über die Einstellungen. */
    private suspend fun askForNotifications(container: AppContainer) {
        if (Build.VERSION.SDK_INT < 33 || container.settings.notificationsAsked) return
        container.store.observeAccount().first { it != null }
        container.settings.notificationsAsked = true
        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun authenticate(automatic: Boolean) {
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) return askSystem(automatic)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = lock.onUnlocked()
        }
        // BIOMETRIC_STRONG lässt sich auf Android 9 nicht mit der Geräte-PIN kombinieren.
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.lock_title))
            .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
            .build()
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback).authenticate(info)
    }

    /**
     * Android 10 zeigt für [BiometricPrompt] mit Geräte-PIN dieselbe Seite, vergisst sie beim Verlassen aber, bevor das
     * Fenster zu ist. Es bliebe über dem Startbildschirm stehen. Direkt geöffnet räumt das System sie selbst weg.
     */
    @Suppress("DEPRECATION")
    private fun askSystem(automatic: Boolean) {
        if (!unlockRequest.ask(automatic)) return
        val intent = getSystemService(KeyguardManager::class.java)
            .createConfirmDeviceCredentialIntent(getString(R.string.lock_title), null)
        if (intent == null) unlockRequest.answered(confirmed = false) else systemUnlock.launch(intent)
    }

    companion object {
        const val EXTRA_CHAT = "chat"
        private const val STATE_ASKED_AT = "unlockAskedAt"
        private val visibility = Dispatchers.IO.limitedParallelism(1)
    }
}
