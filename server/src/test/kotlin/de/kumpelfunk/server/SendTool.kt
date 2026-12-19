package de.kumpelfunk.server

import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.HttpServerApi
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

/** Entwicklerwerkzeug: meldet ein Wegwerf-Konto an, sendet eine Nachricht und wartet auf die Quittung. */
fun main(args: Array<String>): Unit = runBlocking {
    val (invite, to, text) = args
    val store = InMemoryKumpelfunkStore()
    val api = HttpServerApi.create { System.getenv("KUMPELFUNK_URL") ?: "https://kumpelfunk.de" }
    val client = KumpelfunkClient(store, SignalCryptoEngine(store), api, InMemoryImageFiles(), Clock.systemUTC())
    client.register(invite, "pc_" + Random.nextInt(100_000, 999_999))
    val connection = launch { client.run() }
    client.addContact(to)
    val start = System.nanoTime()
    val id = client.sendText(to, text)
    val delivered = withTimeoutOrNull(40.seconds) {
        while (store.outgoing(id)!!.state != MessageState.DELIVERED) delay(50)
        true
    }
    println("$to: ${if (delivered == true) "zugestellt nach ${(System.nanoTime() - start) / 1_000_000} ms" else "NICHT zugestellt, Zustand ${store.outgoing(id)!!.state}"}")
    connection.cancel()
    kotlin.system.exitProcess(if (delivered == true) 0 else 1)
}
