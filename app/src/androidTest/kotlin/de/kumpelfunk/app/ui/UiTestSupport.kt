package de.kumpelfunk.app.ui

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import android.content.Context
import android.os.SystemClock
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
import de.kumpelfunk.app.security.AppLock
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
import kotlinx.coroutines.channels.Channel
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

const val WAIT = 5_000L

/**
 * Für Testregeln, wo gesucht wird. Ohne den StandardTestDispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter,
 * anders als in der App. Direkt übergeben steht er aber neben dem Dispatcher der Testregel im Kontext. Mit zweien verdrängt
 * flowOn(Dispatchers.IO) nur einen: Alles läuft doch im Hauptthread, und die Suche bricht ab („Flow invariant is violated“).
 * Deshalb gibt dieser Kontext den Dispatcher nur auf Nachfrage her und fügt selbst nichts hinzu. Gelesen wird dann wie in der
 * App im Hintergrund: Nach jedem Seitenwechsel erst auf den Inhalt warten.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun testContext(): CoroutineContext = object : CoroutineContext {
    private val dispatcher = StandardTestDispatcher()
    override fun <R> fold(initial: R, operation: (R, CoroutineContext.Element) -> R) = initial
    override fun <E : CoroutineContext.Element> get(key: CoroutineContext.Key<E>) = dispatcher[key]
    override fun minusKey(key: CoroutineContext.Key<*>) = EmptyCoroutineContext
}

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
    var onLogin: suspend () -> Unit = {}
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
        onLogin()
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
        onFrame(ServerFrame.Drained(pushRegistered = pushTokens.isNotEmpty() && !forgetsPushToken, slips = knowsSlips, moments = knowsMoments, clips = knowsClips))
        for (frame in frames) onFrame(frame)
    }

    /** Was der Server über die Verbindung schickt. */
    val frames = Channel<ServerFrame>(Channel.UNLIMITED)

    /** Ob der Server Statuszettel kennt. */
    var knowsSlips = false
    var knowsMoments = false
    var knowsClips = false
    val sent = java.util.concurrent.CopyOnWriteArrayList<ClientFrame>()
    override suspend fun send(frame: ClientFrame) { sent += frame }
    override suspend fun uploadBlob(data: ByteArray) = "a".repeat(43)
    override suspend fun uploadMoment(data: ByteArray) = "b".repeat(43)
    override suspend fun uploadClip(data: ByteArray) = "b".repeat(43)
    val downloads = AtomicInteger()
    var onDownload: suspend () -> Unit = {}
    override suspend fun downloadBlob(id: String, max: Long): ByteArray {
        downloads.incrementAndGet()
        onDownload()
        checkOnline()
        return blobs[id] ?: throw ApiRejected(404, "")
    }
    override suspend fun deleteBlob(id: String) { blobs -= id }
    var onBlock: suspend () -> Unit = {}
    override suspend fun setBlocked(username: String, blocked: Boolean) {
        onBlock()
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
fun testContainer(
    api: FakeServerApi, registeredAs: String? = "anna", lock: AppLock = AppLock(SystemClock::elapsedRealtime), deviceSecure: Boolean = false,
): AppContainer {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val number = testRun.incrementAndGet()
    if (number == 1) {
        context.noBackupFilesDir.listFiles { file -> file.name.startsWith("ui-test") }?.forEach { it.deleteRecursively() }
    }
    val name = "ui-test-$number"
    context.getSharedPreferences("settings-$name", Context.MODE_PRIVATE).edit().clear().commit()
    return AppContainer(context, api, name, lock = lock, deviceSecure = { deviceSecure }, phoneLocked = { false }).also { container ->
        container.settings.consented = true
        if (registeredAs != null) {
            SignalCryptoEngine(container.store).createAccountKeys()
            container.store.saveAccount(registeredAs, "acc-own")
        }
    }
}

/** Wie nach einem Neustart der App: ein neuer Container über Ordner und Einstellungen des letzten. Der alte schreibt nichts mehr. */
fun restartedContainer(api: FakeServerApi, lock: AppLock, deviceSecure: Boolean): AppContainer = AppContainer(
    ApplicationProvider.getApplicationContext(), api, testName, lock = lock, deviceSecure = { deviceSecure }, phoneLocked = { false },
)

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
 * Löst den Knopf direkt aus. [scrollTo] scheitert, wenn die Bildschirmtastatur den Knopf verdeckt,
 * und performClick() träfe ihn dann nicht.
 */
fun SemanticsNodeInteraction.press() = assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)

/** Bevor etwas fehlen darf, das aus einer anderen Quelle käme als das schon Sichtbare: Gelesen wird im Hintergrund, in echter Zeit. */
fun ComposeContentTestRule.settle() = repeat(10) {
    SystemClock.sleep(50)
    waitForIdle()
}

/** Manche Knöpfe sind gesperrt, bis gelesen ist, was sie brauchen. */
fun ComposeContentTestRule.awaitEnabled(text: String) = waitUntil(WAIT) {
    onAllNodesWithText(text).fetchSemanticsNodes().let { it.size == 1 && SemanticsProperties.Disabled !in it.single().config }
}

/** Listen bauen die nächste Zeile auf Vorrat. Sie ist dann schon zu finden, hat aber noch keinen Platz, und ihre Lage stimmt nicht. */
fun SemanticsNode.placed() = generateSequence(layoutInfo) { it.parentInfo }.all { it.isPlaced }

/**
 * Statt performScrollTo(), das mit dem StandardTestDispatcher endlos läuft: Es stößt das Rollen nur an und wartet auf Ruhe, gerollt wird
 * aber erst, wenn die Testuhr läuft. Rollt so weit wie nötig. Geht es nicht weiter, scheitert der Test.
 */
fun ComposeContentTestRule.scrollTo(target: SemanticsNodeInteraction): SemanticsNodeInteraction {
    repeat(10) {
        val node = target.fetchSemanticsNode()
        check(node.placed()) { "Nur auf Vorrat gebaut, die Richtung ist unbekannt: ${node.config}" }
        val list = generateSequence(node.parent) { it.parent }.first { SemanticsProperties.VerticalScrollAxisRange in it.config }
        val above = node.positionInRoot.y - list.boundsInRoot.top
        val below = node.positionInRoot.y + node.size.height - list.boundsInRoot.bottom
        // Ragt es oben und unten hinaus, ist es größer als der Platz.
        val missing = if (above * below > 0) minOf(above, below, compareBy { abs(it) }) else 0f
        if (abs(missing) < 1) return target
        roll(list, if (list.config[SemanticsProperties.VerticalScrollAxisRange].reverseScrolling) -missing else missing)
    }
    throw AssertionError("Lässt sich nicht herholen: ${target.fetchSemanticsNode().config}")
}

/** Statt performScrollToNode(), siehe [scrollTo]. Sucht in [list] von der jetzigen Stelle an vorwärts. */
fun ComposeContentTestRule.scrollTo(list: String, text: String): SemanticsNodeInteraction {
    repeat(40) {
        if (onAllNodesWithText(text).fetchSemanticsNodes().any { it.placed() }) return scrollTo(onNodeWithText(text))
        onNodeWithTag(list).fetchSemanticsNode().let { roll(it, it.size.height * .8f) }
    }
    throw AssertionError("„$text“ steht nicht in der Liste. Zu lesen ist: ${texts()}")
}

private fun ComposeContentTestRule.roll(list: SemanticsNode, by: Float) {
    runOnUiThread { list.config[SemanticsActions.ScrollBy].action!!(0f, by) }
    mainClock.advanceTimeByFrame()
    waitForIdle()
}

/**
 * So niedrig wie ein quer gehaltenes kleines Handy, bei doppelter Schrift. 340 dp bleiben zwischen den Systemleisten. Die des
 * aufrechten Testhandys zählen nicht mit: In diesem Maßstab wären sie fast doppelt so hoch und nähmen der Chatliste den Platz.
 */
@Composable
fun LowScreen(content: @Composable () -> Unit) {
    val configuration = Configuration(LocalConfiguration.current).apply {
        screenWidthDp = 640; screenHeightDp = 340; orientation = Configuration.ORIENTATION_LANDSCAPE
    }
    val scale = LocalContext.current.resources.displayMetrics.widthPixels / 640f
    CompositionLocalProvider(LocalDensity provides Density(scale, 2f), LocalConfiguration provides configuration) {
        Box(Modifier.fillMaxWidth().height(340.dp).consumeWindowInsets(WindowInsets.systemBars.union(WindowInsets.displayCutout))) { content() }
    }
}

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
    openSettings()
    openPage(page)
}

/** In den leuchtenden Stilen liegen sie hinter dem eigenen Bild. */
fun ComposeContentTestRule.openSettings() {
    fun there(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    waitUntil(WAIT) { there("tab/settings") || there("ownPicture") }
    onNodeWithTag(if (there("tab/settings")) "tab/settings" else "ownPicture").performClick()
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
