package de.kumpelfunk.app.ui

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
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
import androidx.lifecycle.lifecycleScope
import de.kumpelfunk.app.KumpelfunkApp
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openChat.value = intent.getStringExtra(EXTRA_CHAT)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            val container by produceState<AppContainer?>(null) {
                value = withContext(Dispatchers.IO) { (application as KumpelfunkApp).container }
                value?.let { askForNotifications(it) }
            }
            KumpelfunkTheme(container?.settings) {
                Surface(Modifier.fillMaxSize()) {
                    container?.let { AppGate(it, lock, deviceSecure, openChat, ::authenticate) }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        deviceSecure = getSystemService(KeyguardManager::class.java).isDeviceSecure
        lock.onForeground()
        door.onReturn()
        reportVisible(true)
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        lock.onBackground()
        door.onLeave()
        reportVisible(false)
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

    private fun authenticate(onSuccess: () -> Unit) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
        }
        // BIOMETRIC_STRONG lässt sich auf Android 9 und 10 nicht mit der Geräte-PIN kombinieren.
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.lock_title))
            .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
            .build()
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback).authenticate(info)
    }

    companion object {
        const val EXTRA_CHAT = "chat"
        private val visibility = Dispatchers.IO.limitedParallelism(1)
    }
}
