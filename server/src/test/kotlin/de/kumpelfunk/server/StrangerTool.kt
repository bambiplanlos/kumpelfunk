package de.kumpelfunk.server

import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.ContactCode
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.HttpServerApi
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import java.io.File
import java.time.Clock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Entwicklerwerkzeug für den Test-Server auf diesem PC: jemand Unbekanntes, der [args] 1 anschreibt.
 * Der eigene Code steht danach in [args] 2, jede neue Zeile in [args] 3 wird gesendet.
 */
fun main(args: Array<String>): Unit = runBlocking {
    val (invite, to, card, lines) = args
    val store = InMemoryKumpelfunkStore()
    val api = HttpServerApi.create { "http://127.0.0.1:8080" }
    val client = KumpelfunkClient(store, SignalCryptoEngine(store), api, InMemoryImageFiles(), Clock.systemUTC())
    client.signUp(invite, "Uwe")
    launch { client.run() }
    launch {
        client.incoming.collect { println("EMPFANGEN: " + ((it.content as? Content.Text)?.text ?: it.content?.javaClass?.simpleName)) }
    }
    File(card).writeText(ContactCode.encode(store.username()!!, store.identityKeyPair.publicKey.serialize(), "Uwe"))
    client.addContact(to)
    println("BEREIT " + store.username())
    var sent = 0
    while (true) {
        val all = File(lines).takeIf { it.exists() }?.readLines().orEmpty()
        for (line in all.drop(sent)) println("GESENDET $line: " + client.sendText(to, line))
        sent = all.size
        delay(300)
    }
}
