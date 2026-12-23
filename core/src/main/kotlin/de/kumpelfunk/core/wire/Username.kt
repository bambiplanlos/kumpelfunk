package de.kumpelfunk.core.wire

import kotlin.random.Random

object Username {
    private const val MAX_LENGTH = 24
    private val VALID = Regex("[a-z0-9_]{3,$MAX_LENGTH}")
    private val NUMBER = Regex("_[0-9]+$")

    /** Kleingeschriebener Name ohne Leerzeichen am Rand, oder null, wenn er ungültig ist. */
    fun normalize(input: String): String? = input.trim().lowercase().takeIf(VALID::matches)

    /**
     * Drei ähnliche Namen, wenn [taken] schon vergeben ist. Ob sie frei sind, zeigt erst die Anmeldung: Eine Abfrage
     * dafür würde jedem verraten, wen es gibt. Die Zahlen werden länger, damit auch häufige Namen noch Platz finden.
     */
    fun suggestions(taken: String, random: Random = Random.Default): List<String> {
        val stem = taken.replace(NUMBER, "").ifEmpty { taken }.take(MAX_LENGTH - 5).trimEnd('_')
        return listOf(10..99, 100..999, 1000..9999).map { "${stem}_${random.nextInt(it.first, it.last + 1)}" }
    }
}
