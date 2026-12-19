package de.kumpelfunk.server

/** KUMPEL-XXXX-XXXX-XXXX mit 60 Bit Zufall, ohne leicht verwechselbare Zeichen (Crockford-Base32). */
object InviteCode {
    private const val PREFIX = "KUMPEL"
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    fun create(): String {
        val letters = randomBytes(12).map { ALPHABET[it.toInt() and 31] }.joinToString("")
        return PREFIX + "-" + letters.chunked(4).joinToString("-")
    }

    /** Groß- und Kleinschreibung, Leerzeichen, Striche und O/0, I/L/1 spielen beim Eintippen keine Rolle. */
    fun hash(input: String): String {
        val letters = input.uppercase().filter { it.isLetterOrDigit() }.removePrefix(PREFIX)
        return sha256(letters.replace('O', '0').replace('I', '1').replace('L', '1'))
    }
}
