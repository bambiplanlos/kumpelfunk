package de.kumpelfunk.app.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform

internal const val SEARCH_PAUSE = 300L

/**
 * Sucht sofort und danach höchstens alle [pause] Millisekunden, immer mit dem letzten Stand. [changes] darf wie ein
 * StateFlow Zwischenstände auslassen. Gesucht wird nur, wenn sich [stamp] geändert hat.
 */
internal fun <T> searchRuns(changes: Flow<*>, stamp: () -> Any, pause: Long = SEARCH_PAUSE, search: () -> T): Flow<T> =
    // Die Pause kommt nach dem Suchen. Ein Warten auf Ruhe käme bei ständigen Änderungen nie dran.
    changes.transform { emit(Unit); delay(pause) }.map { stamp() }.distinctUntilChanged().map { search() }
