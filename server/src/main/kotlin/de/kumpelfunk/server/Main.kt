package de.kumpelfunk.server

import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import kotlin.system.exitProcess

private const val PORT = 8080
private const val USAGE = """Aufruf:
  serve                      Server starten (nur lokal auf Port $PORT, nach außen über Caddy)
  invite [anzahl] [tage]     Einladungscode erzeugen, ohne Angaben für 1 Person und 7 Tage
                             (statt der Tage geht auch "dauer")
  revoke <benutzername>      Konto sperren und löschen, der Name wird frei
Daten liegen in ./server-data oder KUMPELFUNK_DATA.
KUMPELFUNK_FCM: Dienstkonto-Datei von Firebase zum Wecken der Handys."""

fun main(args: Array<String>) {
    val dir = Files.createDirectories(Path.of(System.getenv("KUMPELFUNK_DATA") ?: "server-data"))
    when {
        args.contentEquals(arrayOf("serve")) -> {
            val push = System.getenv("KUMPELFUNK_FCM")?.let { FcmSender(Path.of(it), Clock.systemUTC()) }
            println("Kumpelfunk-Server läuft auf 127.0.0.1:$PORT, Push ${if (push == null) "aus" else "an"}.")
            createServer(dir, PORT, push).start(wait = true)
        }
        args.size in 1..3 && args[0] == "invite" -> {
            val uses = args.getOrElse(1) { "1" }.toIntOrNull()?.takeIf { it > 0 }
            val days = args.getOrElse(2) { "7" }
            if (uses == null || (days != "dauer" && (days.toIntOrNull() ?: 0) <= 0)) usage()
            withAccounts(dir) { println(createInvite(uses, days.toIntOrNull())) }
        }
        args.size == 2 && args[0] == "revoke" -> withAccounts(dir) {
            println(if (revoke(args[1])) "Konto gesperrt, der Name ist frei." else "Konto nicht gefunden.")
        }
        else -> usage()
    }
}

private fun usage(): Nothing {
    System.err.println(USAGE)
    exitProcess(2)
}

private fun withAccounts(dir: Path, block: Accounts.() -> Unit) =
    Database(dir.resolve("kumpelfunk.db")).use { Accounts(it, Clock.systemUTC()).block() }
