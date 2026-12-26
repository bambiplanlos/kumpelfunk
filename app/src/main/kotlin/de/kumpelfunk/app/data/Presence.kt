package de.kumpelfunk.app.data

/**
 * Ob man die App gerade offen und entsperrt vor sich hat. Nur das zählt als „online“, kein Abholen im Hintergrund und kein
 * Anruf über dem Sperrbildschirm. [phoneLocked] ist der Sperrbildschirm von Android, [unlocked] die Sperre der App.
 * Alles wird bei jeder Prüfung neu gefragt: Nach einer Pause sperrt sich die App, bevor sie wieder sichtbar ist, und eine
 * gemerkte Antwort wäre dann überholt.
 */
internal class Presence(
    private val phoneLocked: () -> Boolean, private val unlocked: () -> Boolean, private val account: () -> Boolean,
    private val report: (Boolean) -> Unit,
) {
    private var visible = false
    private var reported = false

    @Synchronized
    fun setVisible(value: Boolean) {
        visible = value
        update()
    }

    /** Nach dem Sperren, Entsperren (Handy oder App), Anmelden oder Löschen. Meldet nur, was sich ändert, zum Beispiel nicht beim Drehen. */
    @Synchronized
    fun update() {
        val now = visible && !phoneLocked() && unlocked() && account()
        if (now == reported) return
        reported = now
        report(now)
    }
}
