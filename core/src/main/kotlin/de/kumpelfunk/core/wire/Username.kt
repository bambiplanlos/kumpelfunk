package de.kumpelfunk.core.wire

object Username {
    private val VALID = Regex("[a-z0-9_]{3,24}")

    /** Kleingeschriebener Name ohne Leerzeichen am Rand, oder null, wenn er ungültig ist. */
    fun normalize(input: String): String? = input.trim().lowercase().takeIf(VALID::matches)
}
