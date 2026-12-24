package de.kumpelfunk.core.call

/**
 * Beschreibungen, mit denen auch Version 1.13 zurechtkommt. Sie kennt kein Bildformat und stürzt schon ab, wenn ein
 * Angebot einen Bildteil enthält. Offen steht deshalb nur der Ton da, alles Weitere in Zeilen, die sie überliest.
 */
object CallSdp {
    private const val HIDDEN = "a=x-more:"
    private const val BUNDLE = "a=group:BUNDLE"
    private const val MID = "a=mid:"

    private fun lines(sdp: String) = sdp.split("\r\n").filter { it.isNotEmpty() }
    private fun text(lines: List<String>) = lines.joinToString("") { "$it\r\n" }

    /** Alle Teile gehören in dasselbe Bündel, sonst bräuchte jeder einen eigenen Weg. */
    private fun bundled(lines: List<String>): List<String> {
        val all = lines.filter { it.startsWith(MID) }.joinToString("") { " " + it.removePrefix(MID) }
        return lines.map { if (it.startsWith(BUNDLE)) BUNDLE + all else it }
    }

    /** So geht das Angebot auf die Reise. */
    fun compatible(offer: String): String {
        val lines = lines(offer)
        val second = lines.withIndex().filter { it.value.startsWith("m=") }.getOrNull(1)?.index ?: return offer
        return text(bundled(lines.take(second)) + lines.drop(second).map { HIDDEN + it })
    }

    /** Das ganze Angebot. Eines von Version 1.13 bleibt, wie es ist. */
    fun full(offer: String): String {
        val (hidden, open) = lines(offer).partition { it.startsWith(HIDDEN) }
        return if (hidden.isEmpty()) offer else text(bundled(open + hidden.map { it.removePrefix(HIDDEN) }))
    }

    /** Version 1.13 antwortet nur auf den Ton. WebRTC verlangt eine Antwort auf jeden Teil, die übrigen gelten als abgelehnt. */
    fun completed(answer: String, offer: String): String {
        val answered = lines(answer).count { it.startsWith("m=") }
        val parts = lines(offer).fold(mutableListOf<MutableList<String>>()) { parts, line ->
            if (line.startsWith("m=")) parts += mutableListOf(line) else parts.lastOrNull()?.add(line)
            parts
        }
        return answer + text(
            parts.drop(answered).flatMap { part ->
                val media = part.first().split(" ").toMutableList().also { it[1] = "0" }.joinToString(" ")
                listOf(media, "c=IN IP4 0.0.0.0", "a=inactive") + part.filter { it.startsWith(MID) }
            },
        )
    }
}
