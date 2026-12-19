package de.kumpelfunk.server

import java.time.Clock

/** Höchstens `perMinute` Aufrufe je Schlüssel und Minute, nur im Arbeitsspeicher. */
class RateLimiter(private val clock: Clock) {
    private class Window(val start: Long, var count: Int)

    private val windows = HashMap<String, Window>()

    val size: Int @Synchronized get() = windows.size

    /** Läuft jede Minute: Adressen nicht länger merken als nötig. */
    @Synchronized
    fun purge() { windows.values.removeIf { clock.millis() - it.start >= MINUTE } }

    @Synchronized
    fun allow(key: String, perMinute: Int): Boolean {
        val now = clock.millis()
        val window = windows[key]?.takeIf { now - it.start < MINUTE } ?: Window(now, 0).also { windows[key] = it }
        return ++window.count <= perMinute
    }

    private companion object { const val MINUTE = 60_000L }
}
