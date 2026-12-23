package de.kumpelfunk.core.media

import java.nio.ByteBuffer

class UncleanVideoException(message: String) : Exception(message)

/**
 * Entfernt aus einem fertig kodierten MP4 alles, was nicht Bild oder Ton ist: Ort, Gerät, Zeiten, Sprache, Namen.
 * Unbekanntes wird geleert statt behalten. Die Länge bleibt gleich, denn die Datei verweist mit festen Stellen
 * auf ihre Bilddaten. Was sich nicht vollständig lesen lässt, wird abgelehnt.
 */
object Mp4Cleaner {
    private val KEEP = mapOf(
        "" to setOf("ftyp", "moov", "mdat"),
        "moov" to setOf("mvhd", "trak"),
        "trak" to setOf("tkhd", "edts", "mdia"),
        "edts" to setOf("elst"),
        "mdia" to setOf("mdhd", "hdlr", "minf"),
        "minf" to setOf("vmhd", "smhd", "dinf", "stbl"),
    )

    private class Box(val type: String, val header: Int, val start: Int, val end: Int)

    fun clean(mp4: ByteArray): ByteArray {
        val data = mp4.copyOf()
        val buffer = ByteBuffer.wrap(data)
        val seen = mutableListOf<String>()
        clean(buffer, "", 0, data.size, seen)
        if (seen.count { it == "moov" } != 1 || "mdat" !in seen || "vide" !in seen) throw UncleanVideoException("no video")
        return data
    }

    private fun clean(data: ByteBuffer, parent: String, from: Int, to: Int, seen: MutableList<String>) {
        for (box in boxes(data, from, to)) {
            if (box.type !in KEEP.getValue(parent)) {
                // Aufgeteilte Filme verweisen anders auf ihre Daten. Unsere Kodierung erzeugt sie nie.
                if (box.type == "moof" || box.type == "mvex") throw UncleanVideoException("fragmented")
                for ((i, c) in "free".withIndex()) data.put(box.header + 4 + i, c.code.toByte())
                erase(data, box.start, box.end)
                continue
            }
            seen += box.type
            when (box.type) {
                "mvhd", "tkhd" -> times(data, box)
                "mdhd" -> {
                    val language = times(data, box) + if (data.get(box.start).toInt() == 1) 12 else 8
                    if (language + 2 > box.end) throw UncleanVideoException("short mdhd")
                    data.putShort(language, UNDEFINED_LANGUAGE)
                }
                "hdlr" -> {
                    if (box.start + 24 > box.end) throw UncleanVideoException("short hdlr")
                    val kind = type(data, box.start + 8)
                    // Eigene Spuren für Ort oder Bewegung haben in einem Video nichts verloren.
                    if (kind != "vide" && kind != "soun") throw UncleanVideoException("track $kind")
                    seen += kind
                    erase(data, box.start + 24, box.end)
                }
                in KEEP -> clean(data, box.type, box.start, box.end, seen)
            }
        }
    }

    /** Leert Erstell- und Änderungszeit und gibt die Stelle dahinter zurück. */
    private fun times(data: ByteBuffer, box: Box): Int {
        if (box.start + 4 > box.end) throw UncleanVideoException("short ${box.type}")
        val end = box.start + 4 + when (data.get(box.start).toInt()) {
            0 -> 8
            1 -> 16
            else -> throw UncleanVideoException("version of ${box.type}")
        }
        if (end > box.end) throw UncleanVideoException("short ${box.type}")
        erase(data, box.start + 4, end)
        return end
    }

    private fun boxes(data: ByteBuffer, from: Int, to: Int): List<Box> {
        val result = mutableListOf<Box>()
        var at = from
        while (at < to) {
            if (to - at < 8) throw UncleanVideoException("rest")
            val short = data.getInt(at).toLong() and 0xffffffffL
            if (short == 1L && to - at < 16) throw UncleanVideoException("rest")
            val size = when (short) {
                0L -> (to - at).toLong()
                1L -> data.getLong(at + 8)
                else -> short
            }
            val header = if (short == 1L) 16 else 8
            if (size < header || size > to - at) throw UncleanVideoException("size")
            result += Box(type(data, at + 4), at, at + header, at + size.toInt())
            at += size.toInt()
        }
        return result
    }

    private fun type(data: ByteBuffer, at: Int) = String(CharArray(4) { (data.get(at + it).toInt() and 0xff).toChar() })

    private fun erase(data: ByteBuffer, from: Int, to: Int) { for (i in from until to) data.put(i, 0) }

    /** „und“ in drei mal fünf Bit. */
    private const val UNDEFINED_LANGUAGE: Short = 0x55C4
}
