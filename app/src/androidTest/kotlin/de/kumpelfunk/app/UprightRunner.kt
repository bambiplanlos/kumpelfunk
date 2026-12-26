package de.kumpelfunk.app

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.annotation.Keep
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import org.junit.runner.Description
import org.junit.runner.notification.RunListener

/**
 * Startet alle Gerätetests, siehe build.gradle.kts. Sie gelten für aufrecht gehaltene Handys, darauf achtet [UprightCheck].
 * Listen bauen Zeilen auf Vorrat, ohne dass sich die Tests damit in die Quere kommen, siehe [prefetchAtOnce].
 */
class UprightRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle) {
        arguments.putString("listener", listOfNotNull(arguments.getString("listener"), UprightCheck::class.java.name).joinToString(","))
        super.onCreate(arguments)
    }

    override fun onStart() {
        prefetchAtOnce()
        super.onStart()
    }

    /**
     * Listen bauen die nächsten Zeilen im Hauptthread auf Vorrat. Reicht die Zeit bis zum nächsten Bild nicht, vertagen sie den Rest
     * auf dieses, und davon weiß waitForIdle() nichts: Der Test liest dann schon die Oberfläche, während der Hauptthread noch daran
     * baut („Detected multithreaded access to SnapshotStateObserver“). Mit beliebig viel Zeit je Bild wird nichts vertagt. Alles
     * läuft in der einen Nachricht an den Hauptthread, die sofort fällig ist, und auf die wartet waitForIdle().
     * Compose hat dafür keine Einstellung. Heißt das Feld nach einem Update anders, soll der Lauf hier scheitern.
     */
    private fun prefetchAtOnce() = Class.forName("androidx.compose.foundation.lazy.layout.AndroidPrefetchScheduler")
        .getDeclaredField("frameIntervalNs").apply { isAccessible = true }.setLong(null, Long.MAX_VALUE / 2)
}

/**
 * Liegt der Bildschirm quer, passt vieles nicht auf ihn, und Dutzende Tests scheitern, ohne dass die App falsch ist.
 * Deshalb endet der ganze Lauf dann sofort, vor dem ersten Test oder vor dem nächsten.
 */
@Keep
class UprightCheck : RunListener() {
    override fun testRunStarted(description: Description) = check()
    override fun testStarted(description: Description) = check()

    private fun check() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val display = DisplayMetrics()
        @Suppress("DEPRECATION")
        instrumentation.targetContext.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(display)
        if (display.widthPixels <= display.heightPixels) return
        val message = "ABGEBROCHEN: Der Bildschirm liegt quer (${display.widthPixels} x ${display.heightPixels}). " +
            "Handy aufrecht stellen, automatisches Drehen ausschalten und neu starten."
        // Das erste liest „am instrument“, das zweite Gradle.
        val result = Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$message\n")
            putString("shortMsg", message)
        }
        instrumentation.finish(Activity.RESULT_CANCELED, result)
        // Android beendet den Prozess gleich. Bis dahin darf kein Test mehr anfangen.
        while (true) SystemClock.sleep(1_000)
    }
}
