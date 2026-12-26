package de.kumpelfunk.app.data

import de.kumpelfunk.core.status.OwnStatus
import de.kumpelfunk.core.store.Contact
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.merge

/** Nur angenommene, sichtbare Kontakte zeigen ihren Status. Der Client nennt andere ohnehin nicht, hier steht es ein zweites Mal. */
internal fun mayShowStatus(contact: Contact): Boolean =
    contact.listed && !contact.request && !contact.blocked && !contact.hidden && contact.pendingIdentityKey == null

/** Was gerade gilt. [minutes] ist die Restdauer von „Nicht stören“, null ohne Ende. */
internal data class StatusNow(val status: OwnStatus, val minutes: Int? = null)

/** „Nicht stören“ geht vor, danach gilt wieder [choice]. Die Minuten sind aufgerundet, also nie 0 oder weniger. */
internal fun statusNow(choice: OwnStatus, until: Long, now: Long): StatusNow = when {
    !isQuiet(until, now) -> StatusNow(choice)
    until == Long.MAX_VALUE -> StatusNow(OwnStatus.QUIET)
    else -> StatusNow(OwnStatus.QUIET, ((until - now + 59_999) / 60_000).toInt())
}

/** Nennt bei jeder Änderung und beim Ablauf von „Nicht stören“, was jetzt gilt. */
internal suspend fun followStatus(choice: StateFlow<OwnStatus>, quiet: QuietEnd, now: () -> Long, tell: (StatusNow) -> Unit) =
    merge(choice, quiet.until).collectLatest {
        // Erst das Ende, dann die Auswahl, umgekehrt wie beim Schreiben. Sonst gälte kurz noch die alte Auswahl.
        val until = quiet.until.value
        tell(statusNow(choice.value, until, now()))
        // In kurzen Schritten, denn im Tiefschlaf des Handys bleibt delay() stehen. Der Ablauf setzt das Ende auf 0,
        // und damit beginnt das hier von vorn.
        if (until != Long.MAX_VALUE) while (quiet.isQuiet(now())) delay((until - now()).coerceIn(1, 60_000))
    }
