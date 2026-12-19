package de.kumpelfunk.app.security

import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppLockTest {
    private var now = 1_000_000L
    private val lock = AppLock { now }

    private fun away(seconds: Long) {
        lock.onBackground()
        now += seconds * 1_000
        lock.onForeground()
    }

    @Test
    fun beimStartGesperrt() {
        assertTrue(lock.locked.value)
        lock.onForeground()
        assertTrue(lock.locked.value)
    }

    @Test
    fun nach59SekundenOffenNach60Gesperrt() {
        lock.onUnlocked()
        assertFalse(lock.locked.value)
        away(59)
        assertFalse(lock.locked.value)
        away(60)
        assertTrue(lock.locked.value)
    }

    @Test
    fun kurzeAbwesenheitenWerdenNichtZusammengezaehlt() {
        lock.onUnlocked()
        repeat(3) { away(40) }
        assertFalse(lock.locked.value)
    }

    @Test
    fun langeBenutzungSperrtNicht() {
        lock.onUnlocked()
        away(1)
        now += 3_600_000
        lock.onForeground()
        assertFalse(lock.locked.value)
    }
}
