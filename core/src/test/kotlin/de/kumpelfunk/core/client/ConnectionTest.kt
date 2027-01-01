package de.kumpelfunk.core.client

import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.net.ServerApi
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.RegisterResponse
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SignedKeysUpload
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Clock
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionTest {
    private open class FakeApi : ServerApi {
        var onLogin: () -> Unit = {}
        override suspend fun register(request: RegisterRequest) = RegisterResponse("acc")
        override suspend fun restoreAccount(
            username: String, authKey: ByteArray, keys: KeyUpload, sign: (ByteArray) -> ByteArray,
        ) = RegisterResponse("acc")
        override suspend fun login(username: String, sign: (ByteArray) -> ByteArray) = onLogin()
        override suspend fun keyBundle(username: String): KeyBundle = throw IOException()
        override suspend fun uploadOneTimeKeys(keys: List<OneTimeKey>) = Unit
    override suspend fun uploadSignedKeys(keys: SignedKeysUpload) = Unit
        override suspend fun connect(onOpen: suspend () -> Unit, onFrame: suspend (ServerFrame) -> Unit) {
            onOpen()
            awaitCancellation()
        }
        override suspend fun send(frame: ClientFrame) = Unit
        override suspend fun uploadBlob(data: ByteArray) = "id"
        override suspend fun uploadMoment(data: ByteArray) = "id"
        override suspend fun uploadClip(data: ByteArray) = "id"
        override suspend fun downloadBlob(id: String, max: Long) = ByteArray(0)
        override suspend fun deleteBlob(id: String) = Unit
    override suspend fun setBlocked(username: String, blocked: Boolean) = Unit
    override suspend fun deleteAccount() = Unit
        override suspend fun createInvite(code: String) = 0L
        override suspend fun callRelay(): de.kumpelfunk.core.wire.RelayResponse = error("nicht gebraucht")
    override suspend fun setPushToken(token: String?) = Unit
    }

    private suspend fun client(api: FakeApi): KumpelfunkClient {
        val store = InMemoryKumpelfunkStore()
        return KumpelfunkClient(store, SignalCryptoEngine(store), api, InMemoryImageFiles(), Clock.systemUTC()).also { it.register("code", "anna") }
    }

    @Test
    fun wartezeitVerdoppeltSichBisEineMinute() = runTest {
        val times = mutableListOf<Long>()
        val api = FakeApi().apply { onLogin = { times += currentTime / 1000; throw IOException("kein Netz") } }
        val job = launch { client(api).run() }
        testScheduler.advanceTimeBy(250_000)
        job.cancel()
        assertEquals(listOf<Long>(0, 1, 3, 7, 15, 31, 63, 123, 183, 243), times)
    }

    @Test
    fun retryNowVerkuerztDieWartezeit() = runTest {
        var online = false
        val api = FakeApi().apply { onLogin = { if (!online) throw IOException("kein Netz") } }
        val client = client(api)
        val job = launch { client.run() }
        testScheduler.advanceTimeBy(40_000)
        assertEquals(ConnectionState.OFFLINE, client.connection.value)
        online = true
        client.retryNow()
        runCurrent()
        assertEquals(ConnectionState.ONLINE, client.connection.value)
        job.cancel()
    }

    @Test
    fun gesperrtesKontoBeendetDieVersuche() = runTest {
        var attempts = 0
        val api = FakeApi().apply { onLogin = { attempts++; throw ApiRejected(401, "") } }
        val client = client(api)
        client.run()
        assertEquals(3, attempts)
        assertEquals(ConnectionState.ACCOUNT_REVOKED, client.connection.value)
    }

    @Test
    fun einzelnerAnmeldefehlerIstKeineSperre() = runTest {
        var attempts = 0
        val api = FakeApi().apply { onLogin = { if (attempts++ == 0) throw ApiRejected(401, "") } }
        val client = client(api)
        val job = launch { client.run() }
        testScheduler.advanceTimeBy(5_000)
        assertEquals(ConnectionState.ONLINE, client.connection.value)
        job.cancel()
    }
}
