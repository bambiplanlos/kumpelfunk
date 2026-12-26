package de.kumpelfunk.app.data

import android.graphics.Bitmap
import android.util.LruCache
import de.kumpelfunk.app.images.decodeForDisplay
import de.kumpelfunk.core.store.ImageFiles
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [photo] und [dim] (Prozent) gelten nur für [ChatBackground.PHOTO].
 * [clear]: Wie durchsichtig die Sprechblasen davor sein sollen, in Prozent, höchstens [Wallpapers.MAX_CLEAR]. null, solange niemand am Regler war:
 * Dann gilt der Standard, der je nach Farben und Motiv kleiner sein kann als [Wallpapers.DEFAULT_CLEAR].
 */
data class Wallpaper(
    val background: ChatBackground, val photo: String? = null, val dim: Int = 0, val clear: Int? = null,
)

/**
 * Das Verzeichnis: je Chat eine Zeile, die Felder mit Tabulator getrennt. [Wallpaper.clear] steht als fünftes nur da, wenn
 * jemand am Regler war. Versionen bis 1.17.1 kennen genau vier und verwerfen Zeilen mit mehr.
 */
internal fun wallpapersToText(all: Map<String, Wallpaper>): String = all.entries.joinToString("\n") { (name, it) ->
    listOfNotNull(name, it.background.name, it.photo.orEmpty(), it.dim, it.clear).joinToString("\t")
}

internal fun wallpapersFromText(text: String): Map<String, Wallpaper> = text.lines().mapNotNull { line ->
    val parts = line.split("\t")
    if (parts.size < 4) return@mapNotNull null
    val background = ChatBackground.entries.firstOrNull { it.name == parts[1] } ?: return@mapNotNull null
    parts[0] to Wallpaper(
        background, parts[2].ifEmpty { null }, parts[3].toIntOrNull()?.coerceIn(0, Wallpapers.MAX_DIM) ?: 0,
        parts.getOrNull(4)?.toIntOrNull()?.coerceIn(0, Wallpapers.MAX_CLEAR),
    )
}.toMap()

/**
 * Hintergründe der Chats und der App, nur auf diesem Handy. Auch die Zuordnung ist verschlüsselt, denn sie enthält Kontaktnamen.
 * [initial] ist die Auswahl aus Versionen vor 1.6. Liest Dateien, also nicht im UI-Thread aufrufen.
 */
class Wallpapers(private val files: ImageFiles, private val initial: () -> ChatBackground) {
    private val state = MutableStateFlow(load())
    private val shown = LruCache<String, Bitmap>(2)

    /** Schlüssel ist der Chat, [ALL] steht für alle ohne eigenen Hintergrund, [APP] für die Hauptseiten. */
    val chosen: StateFlow<Map<String, Wallpaper>> = state.asStateFlow()

    fun of(chat: String?, all: Map<String, Wallpaper> = state.value): Wallpaper =
        if (chat == APP) all[APP] ?: Wallpaper(ChatBackground.PLAIN)
        else all[chat ?: ALL] ?: all[ALL] ?: Wallpaper(initial())

    /** Mit [jpeg] entsteht ein neues Foto. Ohne [wallpaper] gilt wieder der allgemeine Hintergrund. */
    @Synchronized
    fun set(chat: String?, wallpaper: Wallpaper?, jpeg: ByteArray? = null) {
        val saved = if (jpeg == null) wallpaper else {
            val name = "photo-" + UUID.randomUUID()
            files.write(name, jpeg)
            wallpaper!!.copy(photo = name)
        }
        val key = chat ?: ALL
        val before = state.value
        val after = if (saved == null) before - key else before + (key to saved)
        files.write(INDEX, wallpapersToText(after).encodeToByteArray())
        state.value = after
        val used = after.values.mapNotNull { it.photo }
        for (old in before.values.mapNotNull { it.photo }) if (old !in used) files.delete(old)
    }

    /** Alles für eine Sicherung, unverschlüsselt. */
    @Synchronized
    fun export(): Map<String, ByteArray> =
        (state.value.values.mapNotNull { it.photo } + INDEX).mapNotNull { name -> files.read(name)?.let { name to it } }.toMap()

    @Synchronized
    fun import(saved: Map<String, ByteArray>) {
        files.clear()
        for ((name, data) in saved) if (name == INDEX || PHOTO.matches(name)) files.write(name, data)
        state.value = load()
    }

    private fun load(): Map<String, Wallpaper> = files.read(INDEX)?.let { wallpapersFromText(it.decodeToString()) }.orEmpty()

    /** Die zuletzt gezeigten Bilder bleiben im Speicher, damit App und Chat ohne Aufblitzen wechseln. */
    fun cached(photo: String): Bitmap? = shown.get(photo)

    /** null, wenn die Datei fehlt oder beschädigt ist. */
    fun load(photo: String): Bitmap? = cached(photo)
        ?: files.read(photo)?.let { decodeForDisplay(it, MAX_SIDE) }?.also { shown.put(photo, it) }

    @Synchronized
    fun clear() {
        files.clear()
        shown.evictAll()
        state.value = emptyMap()
    }

    companion object {
        const val ALL = ""
        /** Kann kein Benutzername und keine Gruppe sein. */
        const val APP = "*"
        const val MAX_DIM = 80
        const val DEFAULT_CLEAR = 25
        const val MAX_CLEAR = 90
        const val MAX_SIDE = 2048
        private const val INDEX = "index"
        private val PHOTO = Regex("photo-[0-9a-f-]{36}")
    }
}
