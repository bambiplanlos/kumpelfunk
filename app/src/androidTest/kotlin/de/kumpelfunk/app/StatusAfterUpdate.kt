package de.kumpelfunk.app

import androidx.annotation.Keep
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.status.OwnStatus
import de.kumpelfunk.core.status.StatusKind
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Was [UpdateTest] nach dem Update auf 1.18 zusätzlich prüft: Niemand teilt ungefragt seinen Status. */
@Keep
class StatusAfterUpdate : AfterUpdate {
    override fun untouched(phones: List<AppContainer>) {
        for (phone in phones) {
            assertFalse(phone.store.statusSharing(), "Status wird geteilt")
            assertTrue(phone.store.allStatusKeys().isEmpty())
            assertTrue(phone.client.statuses.value.isEmpty())
            assertFalse(phone.settings.isQuiet(), "Nicht stören ist an")
            assertEquals(0, phone.settings.quietUntil.value)
            assertEquals(OwnStatus.AUTO, phone.settings.ownStatus.value)
            assertTrue(phone.wallpapers.chosen.value.values.all { it.clear == null }, "Alte Hintergründe bekommen den Standard")
        }
    }

    override suspend fun use(one: AppContainer, other: AppContainer, uninvolved: List<AppContainer>) {
        val both = listOf(one, other)
        for (phone in both) phone.client.setPresent(true)
        one.client.setStatusSharing(true)
        assertTrue(one.store.statusSharing())
        delay(2_000)
        assertTrue(both.all { it.client.statuses.value.isEmpty() }, "Einer allein genügt nicht")
        other.client.setStatusSharing(true)
        one.settings.setOwnStatus(OwnStatus.AWAY)
        other.settings.setQuietUntil(Long.MAX_VALUE)
        sees(other, one, StatusKind.AWAY)
        sees(one, other, StatusKind.QUIET)
        untouched(uninvolved)
    }

    private suspend fun sees(viewer: AppContainer, shown: AppContainer, kind: StatusKind) {
        val name = shown.store.username()!!
        try {
            withTimeout(90_000) { while (viewer.client.statuses.value[name]?.kind != kind) delay(100) }
        } catch (e: TimeoutCancellationException) {
            throw AssertionError("nicht zu sehen: ${kind.name}", e)
        }
    }
}
