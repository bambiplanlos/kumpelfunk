package de.kumpelfunk.app.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import de.kumpelfunk.app.ui.FakeServerApi
import de.kumpelfunk.app.ui.message
import de.kumpelfunk.app.ui.testContainer
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class WakeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val api = FakeServerApi()
    private val container = testContainer(api)
    private val work = WorkManager.getInstance(context)

    /** Auch ein schon gelaufener Auftrag zählt: Das Testhandy hat ja Netz. */
    private fun scheduled() = work.getWorkInfosForUniqueWork(FetchWorker.NAME).get()
        .any { it.state != WorkInfo.State.CANCELLED }

    @After
    fun after() {
        work.cancelUniqueWork(FetchWorker.NAME).result.get()
        work.cancelUniqueWork(FetchWorker.POLL).result.get()
        work.pruneWork().result.get()
    }

    private suspend fun eventually(condition: () -> Boolean) =
        withTimeout(10_000) { while (!condition()) delay(50) }

    @Test
    fun weckenMitNetzHoltAb(): Unit = runBlocking {
        assertTrue(container.onWake())
        assertEquals(1, api.logins)
        assertFalse(scheduled())
    }

    @Test
    fun weckenOhneNetzPlantNachholen(): Unit = runBlocking {
        api.offline = true
        assertFalse(container.onWake())
        assertTrue(scheduled())
    }

    @Test
    fun pushKennungWirdEinmalHochgeladenUndBeiWechselErneut(): Unit = runBlocking {
        container.onPushToken("a")
        eventually { api.pushTokens == listOf<String?>("a") }
        container.onPushToken("a")
        container.onWake()
        assertEquals(listOf<String?>("a"), api.pushTokens.toList())
        api.offline = true
        container.onPushToken("b")
        delay(300)
        api.offline = false
        container.onWake()
        eventually { api.pushTokens == listOf<String?>("a", "b") }
    }

    private fun polling() = work.getWorkInfosForUniqueWork(FetchWorker.POLL).get().any { !it.state.isFinished }

    @Test
    fun ohneWeckKennungRegelmaessigNachsehenBisEsWiederGeht(): Unit = runBlocking {
        container.onPushUnavailable()
        assertTrue(container.pushBlocked.value)
        eventually { polling() }
        container.onPushToken("a")
        assertFalse(container.pushBlocked.value)
        eventually { !polling() }
        container.onPushUnavailable()
        assertFalse(container.pushBlocked.value, "Eine vorhandene Kennung gilt weiter")
    }

    @Test
    fun vomServerVergesseneKennungWirdNeuHochgeladen(): Unit = runBlocking {
        container.onPushToken("a")
        eventually { api.pushTokens.size == 1 }
        container.onWake()
        delay(300)
        assertEquals(1, api.pushTokens.size)
        api.forgetsPushToken = true
        container.onWake()
        eventually { api.pushTokens == listOf<String?>("a", "a") }
    }

    @Test
    fun verlassenDerAppMitWartenderNachrichtPlantNachholen(): Unit = runBlocking {
        api.offline = true
        container.store.saveContact(Contact("bob"))
        container.store.saveMessage(message("1", "wartet", MessageState.WAITING))
        container.store.putOutbox(OutboxItem("1", "bob", null))
        container.setVisible(true)
        container.setVisible(false, lingerMillis = 100)
        eventually { scheduled() }
    }
}
