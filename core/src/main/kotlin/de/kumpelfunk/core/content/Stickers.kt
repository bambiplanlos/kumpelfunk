package de.kumpelfunk.core.content

private val STICKER_NAME = Regex("[a-z0-9_]{1,32}")

/** null, wenn der Name unbrauchbar ist. Er kommt auch von anderen Handys. Welche Sticker es gibt, weiß nur die Oberfläche. */
fun cleanSticker(name: String): String? = name.takeIf(STICKER_NAME::matches)
