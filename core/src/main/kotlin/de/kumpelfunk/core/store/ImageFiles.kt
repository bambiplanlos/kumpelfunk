package de.kumpelfunk.core.store

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Ablage der Bilder auf dem eigenen Gerät. Namen bestehen nur aus Hex-Ziffern. */
interface ImageFiles {
    fun write(name: String, jpeg: ByteArray)
    fun read(name: String): ByteArray?
    fun exists(name: String): Boolean
    fun delete(name: String)
    fun clear()

    /** Alle Dateien im Ordner, auch halb geschriebene. Leer, wenn er sich nicht lesen lässt. */
    fun names(): Set<String>
}

/** Die id kommt bei empfangenen Nachrichten von außen und darf nie direkt Dateiname sein. */
internal fun imageName(chat: String, outgoing: Boolean, id: String): String =
    MessageDigest.getInstance("SHA-256").digest("$outgoing|$chat|$id".toByteArray())
        .joinToString("") { "%02x".format(it) }

class InMemoryImageFiles : ImageFiles {
    private val files = ConcurrentHashMap<String, ByteArray>()
    override fun write(name: String, jpeg: ByteArray) { files[name] = jpeg }
    override fun read(name: String) = files[name]
    override fun exists(name: String) = files.containsKey(name)
    override fun delete(name: String) { files.remove(name) }
    override fun clear() = files.clear()
    override fun names(): Set<String> = files.keys.toSet()
}
