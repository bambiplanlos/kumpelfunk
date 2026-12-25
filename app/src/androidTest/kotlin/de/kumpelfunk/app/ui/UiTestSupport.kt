package de.kumpelfunk.app.ui

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.net.ServerApi
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.RegisterResponse
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SignedKeysUpload
import kotlinx.coroutines.awaitCancellation
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

const val WAIT = 5_000L

/**
 * Baut die Oberfläche im Hauptthread wieder ab. Bliebe sie stehen, würde die Testregel die laufenden
 * Effekte am Ende im Test-Thread abbrechen, und androidx.lifecycle verweigert das.
 */
class TestScreen(private val compose: ComposeContentTestRule) {
    var visible by mutableStateOf(true)
        private set

    fun show(content: @Composable () -> Unit) = compose.setContent { if (visible) content() }

    fun close() {
        compose.runOnUiThread { visible = false }
        compose.waitForIdle()
    }
}

/** Server im Arbeitsspeicher: kennt Schlüsselpakete, stellt aber nichts zu. */
class FakeServerApi : ServerApi {
    var registerError: Exception? = null
    var offline = false
    var revoked = false
    var deletions = 0
    val blocks = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Boolean>>()
    var logins = 0
    val pushTokens = java.util.concurrent.CopyOnWriteArrayList<String?>()
    val blobs = mutableMapOf<String, ByteArray>()
    val registered = mutableListOf<String>()
    val taken = mutableSetOf<String>()
    private val bundles = mutableMapOf<String, KeyBundle>()

    /** Legt einen Benutzer an und gibt seinen Schlüssel zurück. */
    fun addUser(name: String): ByteArray {
        val keys = SignalCryptoEngine(InMemoryKumpelfunkStore()).createAccountKeys()
        bundles[name] = KeyBundle(
            "acc-" + keys.registrationId, keys.identityKey, keys.registrationId, keys.signedPreKey, keys.kyberPreKey, null,
        )
        return keys.identityKey
    }

    var inviteError: Exception? = null
    val invites = java.util.concurrent.CopyOnWriteArrayList<String>()

    override suspend fun callRelay(): de.kumpelfunk.core.wire.RelayResponse = error("nicht gebraucht")
    override suspend fun createInvite(code: String): Long {
        checkOnline()
        inviteError?.let { throw it }
        invites += code
        return System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000
    }

    private fun checkOnline() { if (offline) throw IOException("offline") }

    override suspend fun register(request: RegisterRequest): RegisterResponse {
        checkOnline()
        registerError?.let { throw it }
        if (request.username in taken) throw ApiRejected(409, "NAME_TAKEN")
        registered += request.username
        return RegisterResponse("acc-own")
    }
    /** Das Konto aus der Sicherung gibt es nicht mehr. */
    var accountGone = false
    val restored = mutableListOf<String>()

    override suspend fun restoreAccount(
        username: String, authKey: ByteArray, keys: KeyUpload, sign: (ByteArray) -> ByteArray,
    ): RegisterResponse {
        checkOnline()
        if (accountGone) throw ApiRejected(401, "")
        restored += username
        return RegisterResponse("acc-new")
    }
    override suspend fun login(username: String, sign: (ByteArray) -> ByteArray) {
        logins++
        checkOnline()
        if (revoked) throw ApiRejected(401, "")
    }
    override suspend fun keyBundle(username: String): KeyBundle {
        checkOnline()
        return bundles[username] ?: throw ApiRejected(404, "UNKNOWN_USER")
    }
    override suspend fun uploadOneTimeKeys(keys: List<OneTimeKey>) = Unit
    override suspend fun uploadSignedKeys(keys: SignedKeysUpload) = Unit
    /** Was der Server über die Weck-Kennung sagt. */
    var forgetsPushToken = false

    override suspend fun connect(onOpen: suspend () -> Unit, onFrame: suspend (ServerFrame) -> Unit) {
        onOpen()
        onFrame(ServerFrame.Drained(pushRegistered = pushTokens.isNotEmpty() && !forgetsPushToken))
        awaitCancellation()
    }
    override suspend fun send(frame: ClientFrame) = Unit
    override suspend fun uploadBlob(data: ByteArray) = "a".repeat(43)
    override suspend fun downloadBlob(id: String): ByteArray {
        checkOnline()
        return blobs[id] ?: throw ApiRejected(404, "")
    }
    override suspend fun deleteBlob(id: String) { blobs -= id }
    override suspend fun setBlocked(username: String, blocked: Boolean) {
        checkOnline()
        blocks += username to blocked
    }
    override suspend fun deleteAccount() {
        checkOnline()
        deletions++
    }
    override suspend fun setPushToken(token: String?) {
        checkOnline()
        pushTokens += token
    }
}

private val testRun = AtomicInteger()

/** So heißen die Einstellungen des zuletzt gebauten Containers. */
val testName: String get() = "ui-test-${testRun.get()}"

/** Jeder Test bekommt einen eigenen Ordner, denn die Datenbank des vorigen kann noch offen sein. */
fun testContainer(api: FakeServerApi, registeredAs: String? = "anna"): AppContainer {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val number = testRun.incrementAndGet()
    if (number == 1) {
        context.noBackupFilesDir.listFiles { file -> file.name.startsWith("ui-test") }?.forEach { it.deleteRecursively() }
    }
    val name = "ui-test-$number"
    context.getSharedPreferences("settings-$name", Context.MODE_PRIVATE).edit().clear().commit()
    return AppContainer(context, api, name).also { container ->
        container.settings.consented = true
        if (registeredAs != null) {
            SignalCryptoEngine(container.store).createAccountKeys()
            container.store.saveAccount(registeredAs, "acc-own")
        }
    }
}

fun message(id: String, text: String?, state: MessageState, chat: String = "bob", time: Long = 1_000) = StoredMessage(
    id, chat, state !in setOf(MessageState.RECEIVED, MessageState.UNDECRYPTABLE), text?.let { Content.Text(it) },
    state, time, read = false,
)

/** Stille als WAV, das spielt jedes Handy ab. */
fun silence(millis: Int): ByteArray {
    val size = 8 * millis * 2
    return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
        put("data".toByteArray()).putInt(size)
    }.array()
}

/**
 * Löst den Knopf direkt aus. performScrollTo() läuft endlos, wenn die Bildschirmtastatur den Knopf verdeckt,
 * und performClick() träfe ihn dann nicht.
 */
fun SemanticsNodeInteraction.press() = assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)

/** Steht über der Chatliste. In Prüf-Builds heißt die App anders. */
val APP_NAME: String get() = ApplicationProvider.getApplicationContext<Context>().getString(de.kumpelfunk.app.R.string.app_name)

fun ComposeContentTestRule.count(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().size
fun ComposeContentTestRule.await(text: String) = try {
    waitUntil(WAIT) { count(text) > 0 }
} catch (_: ComposeTimeoutException) {
    throw ComposeTimeoutException("„$text“ fehlt. Zu lesen ist: ${texts()}")
}

const val EMPTY = "Hol deinen ersten Kumpel dazu"

fun ComposeContentTestRule.back() = onNodeWithContentDescription("Zurück").performClick()

fun ComposeContentTestRule.openSettings(page: SettingsPage) {
    onNodeWithTag("tab/settings").performClick()
    openPage(page)
}

/** Von der Startseite der Einstellungen aus. */
fun ComposeContentTestRule.openPage(page: SettingsPage) {
    val tag = "settings/$page"
    fun there() = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    waitUntil(WAIT) { there() }
    onNodeWithTag(tag).press()
    waitUntil(WAIT) { !there() }
}

/** Alles, was gerade zu lesen ist. */
fun ComposeContentTestRule.texts(): List<String> =
    onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
        .map { it.config[SemanticsProperties.Text].joinToString() }

/** Ob der ganze Knopf auf dem Bildschirm liegt. Ein Fenster kann über den Rand ragen, ohne dass Compose es merkt. */
fun SemanticsNodeInteraction.assertOnScreen() {
    val node = fetchSemanticsNode()
    val display = android.util.DisplayMetrics()
    @Suppress("DEPRECATION")
    ApplicationProvider.getApplicationContext<Context>().getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealMetrics(display)
    val top = node.positionOnScreen.y
    check(top >= 0 && top + node.size.height <= display.heightPixels) { "von $top bis ${top + node.size.height}, Bildschirm ${display.heightPixels}" }
}
