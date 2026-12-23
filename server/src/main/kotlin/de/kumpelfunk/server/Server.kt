package de.kumpelfunk.server

import io.ktor.server.application.ApplicationStopped
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.netty.handler.timeout.ReadTimeoutHandler
import java.nio.file.Path
import java.time.Clock
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Nur vom selben Rechner erreichbar. Nach außen spricht Caddy, und zwar ausschließlich mit TLS. */
fun createServer(
    dataDir: Path,
    port: Int,
    push: PushSender? = null,
    deadAfter: Duration = 10.minutes,
    relay: Relay? = null,
): EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration> {
    val db = Database(dataDir.resolve("kumpelfunk.db"))
    return embeddedServer(
        Netty,
        applicationEnvironment(),
        configure = {
            // Handys verschwinden oft ohne Abmeldung. Lebende Verbindungen antworten alle 4 Minuten auf den Ping.
            channelPipelineConfig = {
                addFirst(ReadTimeoutHandler(deadAfter.inWholeMilliseconds, TimeUnit.MILLISECONDS))
            }
            connector {
                host = "127.0.0.1"
                this.port = port
            }
        },
    ) {
        monitor.subscribe(ApplicationStopped) { db.close() }
        kumpelfunkModule(db, Clock.systemUTC(), dataDir.resolve("blobs"), pushSender = push, relay = relay)
    }
}
