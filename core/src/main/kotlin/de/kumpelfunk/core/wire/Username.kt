package de.kumpelfunk.core.wire

import java.security.SecureRandom

object Username {
    private const val MAX_LENGTH = 24
    private val VALID = Regex("[a-z0-9_]{3,$MAX_LENGTH}")
    private const val ID = "abcdefghijklmnopqrstuvwxyz0123456789"

    /** Kleingeschriebener Name ohne Leerzeichen am Rand, oder null, wenn er ungültig ist. */
    fun normalize(input: String): String? = input.trim().lowercase().takeIf(VALID::matches)

    /** Kennung eines neuen Kontos. Niemand bekommt sie zu sehen, und erraten lässt sie sich nicht. */
    fun random(): String = SecureRandom().let { random -> "k" + String(CharArray(MAX_LENGTH - 1) { ID[random.nextInt(ID.length)] }) }
}
