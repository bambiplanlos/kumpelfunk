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
  inviting all|operator      Einladen in der App: alle (5 in 7 Tagen) oder nur Konten ohne Grenze
  unlimited <kennung> on|off Dieses Konto darf ohne Grenze einladen
  revoke <benutzername>      Konto sperren und löschen, der Name wird frei
  delete <benutzername>      Konto auf Wunsch per E-Mail löschen, der Name bleibt gesperrt
  free <benutzername>        Namen eines gelöschten Kontos wieder freigeben
Daten liegen in ./server-data oder KUMPELFUNK_DATA.
KUMPELFUNK_FCM: Dienstkonto-Datei von Firebase zum Wecken der Handys.
KUMPELFUNK_TURN: Datei mit dem Geheimnis des Vermittlers für Anrufe, dazu KUMPELFUNK_TURN_URLS (mit Komma getrennt)."""

fun main(args: Array<String>) {
    val dir = Files.createDirectories(Path.of(System.getenv("KUMPELFUNK_DATA") ?: "server-data"))
    when {
        args.contentEquals(arrayOf("serve")) -> {
            val push = System.getenv("KUMPELFUNK_FCM")?.let { FcmSender(Path.of(it), Clock.systemUTC()) }
            val relay = System.getenv("KUMPELFUNK_TURN")?.let { Relay.load(Path.of(it), System.getenv("KUMPELFUNK_TURN_URLS").orEmpty()) }
            println(
                "Kumpelfunk-Server läuft auf 127.0.0.1:$PORT, Push ${if (push == null) "aus" else "an"}, " +
                    "Anrufe ${if (relay == null) "aus" else "an"}.",
            )
            createServer(dir, PORT, push, relay = relay).start(wait = true)
        }
        args.size in 1..3 && args[0] == "invite" -> {
            val uses = args.getOrElse(1) { "1" }.toIntOrNull()?.takeIf { it > 0 }
            val days = args.getOrElse(2) { "7" }
            if (uses == null || (days != "dauer" && (days.toIntOrNull() ?: 0) <= 0)) usage()
            withAccounts(dir) { println(createInvite(uses, days.toIntOrNull())) }
        }
        args.size == 2 && args[0] == "inviting" && args[1] in setOf("all", "operator") ->
            Database(dir.resolve("kumpelfunk.db")).use {
                Invites(it, Clock.systemUTC()).setOpen(args[1] == "all")
                println(if (args[1] == "all") "Alle dürfen einladen." else "Nur Konten ohne Grenze dürfen einladen.")
            }
        args.size == 3 && args[0] == "unlimited" && args[2] in setOf("on", "off") ->
            Database(dir.resolve("kumpelfunk.db")).use {
                val found = Invites(it, Clock.systemUTC()).setUnlimited(args[1], args[2] == "on")
                println(if (!found) "Konto nicht gefunden." else if (args[2] == "on") "Lädt ohne Grenze ein." else "Es gilt wieder die Grenze.")
            }
        args.size == 2 && args[0] == "revoke" -> withAccounts(dir) {
            println(if (revoke(args[1])) "Konto gesperrt, der Name ist frei." else "Konto nicht gefunden.")
        }
        args.size == 2 && args[0] == "delete" -> Database(dir.resolve("kumpelfunk.db")).use { db ->
            val accounts = Accounts(db, Clock.systemUTC(), NameHash.load(dir))
            val account = accounts.authKey(args[1])?.first
            val blobs = Blobs(dir.resolve("blobs"), db, Clock.systemUTC(), 0)
            account?.let(accounts::deleteOwn)?.forEach(blobs::delete)
            println(if (account != null) "Konto gelöscht, der Name bleibt gesperrt." else "Konto nicht gefunden.")
        }
        args.size == 2 && args[0] == "free" -> withAccounts(dir) {
            println(if (free(args[1])) "Der Name ist wieder frei." else "Der Name war nicht gesperrt.")
        }
        else -> usage()
    }
}

private fun usage(): Nothing {
    System.err.println(USAGE)
    exitProcess(2)
}

private fun withAccounts(dir: Path, block: Accounts.() -> Unit) =
    Database(dir.resolve("kumpelfunk.db")).use { Accounts(it, Clock.systemUTC(), NameHash.load(dir)).block() }
