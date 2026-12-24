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
    private var cameraDenied by mutableStateOf(false)
    private var ready: AppContainer? = null
    private var visible = false
    private val camera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraDenied = !granted
        if (granted) ready?.calls?.setCamera(true)
    }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) wanted?.let(calls::accept) else denied = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wanted = savedInstanceState?.getString(ACCEPT)
        cameraDenied = intent.getBooleanExtra(CAMERA_DENIED, false)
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
                ready = value
                report()
                if (savedInstanceState == null) intent.getStringExtra(ACCEPT)?.let(::accept)
            }
            KumpelfunkTheme(container?.settings) {
                Surface(Modifier.fillMaxSize()) {
                    container?.let { CallScreen(it, deviceLocked, denied, cameraDenied, ::accept, ::startCamera, ::unlock, ::finish) }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        report()
    }

    /** Verlassen oder Bildschirm aus: Die Kamera geht aus, der Ton läuft weiter. Drehen kommt hier nicht an. */
    override fun onStop() {
        visible = false
        report()
        super.onStop()
    }

    private fun report() {
        deviceLocked = getSystemService(KeyguardManager::class.java).isDeviceLocked
        ready?.calls?.setScreen(visible, unlocked = !deviceLocked)
    }

    private fun startCamera() {
        cameraDenied = false
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) ready?.calls?.setCamera(true)
        else camera.launch(Manifest.permission.CAMERA)
    }

    private fun unlock() = getSystemService(KeyguardManager::class.java).requestDismissKeyguard(
        this, object : KeyguardManager.KeyguardDismissCallback() { override fun onDismissSucceeded() = report() },
    )

    override fun onResume() {
        super.onResume()
        report()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        report()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        cameraDenied = intent.getBooleanExtra(CAMERA_DENIED, false)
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
        private const val CAMERA_DENIED = "camera-denied"

        /** [accept] ist die Kennung des Anrufs, den man gerade angenommen hat. */
        fun intent(context: Context, accept: String? = null, cameraDenied: Boolean = false): Intent = Intent(context, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(ACCEPT, accept).putExtra(CAMERA_DENIED, cameraDenied)
    }
}
