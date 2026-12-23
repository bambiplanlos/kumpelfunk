package de.kumpelfunk.app.call

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import de.kumpelfunk.app.KumpelfunkApp
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.ui.CallScreen
import de.kumpelfunk.app.ui.KumpelfunkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Zeigt nur das Gespräch, auch über dem Sperrbildschirm und trotz App-Sperre. Von hier führt kein Weg zu den Chats.
 */
class CallActivity : ComponentActivity() {
    private val calls get() = (application as KumpelfunkApp).container.calls
    /** Der Anruf, für den gerade nach dem Mikrofon gefragt wird. Bis zur Antwort kann schon ein anderer klingeln. */
    private var wanted: String? = null
    private var denied by mutableStateOf(false)
    private var deviceLocked by mutableStateOf(true)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) wanted?.let(calls::accept) else denied = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wanted = savedInstanceState?.getString(ACCEPT)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        enableEdgeToEdge()
        setContent {
            val container by produceState<AppContainer?>(null) {
                value = withContext(Dispatchers.IO) { (application as KumpelfunkApp).container }
                if (savedInstanceState == null) intent.getStringExtra(ACCEPT)?.let(::accept)
            }
            KumpelfunkTheme(container?.settings) {
                Surface(Modifier.fillMaxSize()) {
                    container?.let { CallScreen(it, deviceLocked, denied, onAccept = ::accept, onClose = ::finish) }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        deviceLocked = getSystemService(KeyguardManager::class.java).isDeviceLocked
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        deviceLocked = getSystemService(KeyguardManager::class.java).isDeviceLocked
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(ACCEPT)?.let(::accept)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(ACCEPT, wanted)
    }

    private fun accept(id: String) {
        wanted = id
        denied = false
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return calls.accept(id)
        // Über dem Sperrbildschirm zeigt Android die Frage nach dem Mikrofon nicht.
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, null)
        permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    companion object {
        private const val ACCEPT = "accept"

        /** [accept] ist die Kennung des Anrufs, den man gerade angenommen hat. */
        fun intent(context: Context, accept: String? = null): Intent = Intent(context, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(ACCEPT, accept)
    }
}
