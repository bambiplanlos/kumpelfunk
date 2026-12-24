package de.kumpelfunk.server

import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import java.net.Inet6Address
import java.net.InetAddress
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Schützt den Server davor, dass ein einzelnes Konto ihn vollschreibt. */
data class Limits(
    val waitingPerRecipient: Int = 1_000,
    /** Was an Gruppen geht, bleibt 30 Tage liegen, also Platz für einige Videos. */
    val blobBytesPerAccount: Long = 500L * 1024 * 1024,
    /** Eine Nachricht an eine volle Gruppe sind 49 Umschläge. */
    val messagesPerMinute: Int = 1_500,
    /** Damit ein Absender nicht das ganze Postfach belegt und alle anderen aussperrt. */
    val waitingPerSender: Int = 300,
    val receiptsPerAccount: Int = 10_000,
    val uploadsAtOnce: Int = 3,
    /** So lange darf ein Upload stocken. Langsam darf er sein: 30 MB brauchen mit gedrosseltem Tarif über eine Stunde. */
    val uploadStall: Duration = 1.minutes,
    val uploadTime: Duration = 3.hours,
    /** So viel Platz bleibt auf der Festplatte immer frei, für Datenbank, Sicherung und andere Dienste. */
    val freeDiskBytes: Long = 2L * 1024 * 1024 * 1024,
)

private val LOOPBACK = setOf("127.0.0.1", "0:0:0:0:0:0:0:1", "::1", "localhost")
private val IP = Regex("[0-9a-fA-F:.]+")

/**
 * Adresse des Handys. Caddy hängt sie hinten an X-Forwarded-For an, alles davor kann gefälscht sein.
 * Bei IPv6 zählt der ganze Anschluss (/64), sonst ließe sich jede Grenze durch neue Adressen umgehen.
 */
fun ApplicationCall.clientIp(): String {
    val direct = request.origin.remoteAddress
    if (direct !in LOOPBACK) return direct
    val forwarded = request.headers.getAll("X-Forwarded-For")?.lastOrNull()?.substringAfterLast(',')?.trim()
    if (forwarded == null || !IP.matches(forwarded)) return direct
    val address = runCatching { InetAddress.getByName(forwarded) }.getOrNull() ?: return direct
    return if (address is Inet6Address) address.address.copyOf(8).joinToString("") { "%02x".format(it) } else address.hostAddress
}
