package de.kumpelfunk.core.wire

import java.security.MessageDigest
import java.security.SecureRandom

/** KUMPEL-XXXX-XXXX-XXXX mit 60 Bit Zufall, ohne leicht verwechselbare Zeichen (Crockford-Base32). */
object InviteCode {
    private const val PREFIX = "KUMPEL"
    private const val LETTERS = 12
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private val FORM = Regex("KUMPEL(-[$ALPHABET]{4}){3}")
    private val random = SecureRandom()

    fun create(): String {
        val letters = List(LETTERS) { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        return PREFIX + "-" + letters.chunked(4).joinToString("-")
    }

    /** Genau so geschrieben, wie [create] es tut. */
    fun isValid(code: String): Boolean = FORM.matches(code)

    /**
     * Groß- und Kleinschreibung, Leerzeichen, Striche und O/0, I/L/1 spielen beim Eintippen keine Rolle.
     * Es zählen nur die letzten zwölf Zeichen, ein Tippfehler im Wort KUMPEL davor stört also nicht.
     */
    fun hash(input: String): String {
        val letters = input.uppercase().filter { it.isLetterOrDigit() }.takeLast(LETTERS)
            .replace('O', '0').replace('I', '1').replace('L', '1')
        return MessageDigest.getInstance("SHA-256").digest(letters.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
